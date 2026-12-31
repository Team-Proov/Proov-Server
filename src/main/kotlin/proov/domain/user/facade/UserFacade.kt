package proov.domain.user.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.LoginAttemptService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.s3.enums.ImageTargetType
import proov.domain.s3.service.S3Service
import proov.domain.user.dto.command.IssueSignUpImageUploadUrlCommand
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.dto.response.UserProfileResponse
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Component
class UserFacade(
    private val userService: UserService,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val loginAttemptService: LoginAttemptService,
    private val refreshTokenService: RefreshTokenService,
    private val s3Service: S3Service,
    private val transactionTemplate: TransactionTemplate,
) {
    // 가입 전에는 Access Token이 없다. 미사용 로그인 시도에 발급한 nonce와 소셜 ID 토큰의 서명까지 확인한다.
    fun issueSignUpImageUploadUrl(
        command: IssueSignUpImageUploadUrlCommand,
    ): ImageUploadUrlResponse {
        val attempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)
        val account = socialTokenVerifier.verify(command.provider, command.idToken, attempt.nonceHash)

        // 공개키를 읽는 사이 만료되거나 이미 가입한 계정은 주소를 발급하지 않는다. 이 시도는 실제 가입할 때 소비한다.
        loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)
        if (userService.findBySocialAccount(account.provider, account.socialId) != null) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }

        val ownerHash = signUpImageOwnerHash(command.loginToken, account)

        return s3Service.issueSignUpImageUploadUrl(ownerHash, command.upload)
    }

    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 로그인에서 남겨 둔 미가입 계정의 로그인 시도가 아직 유효한지 확인한다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 외부 공개키 조회는 가입 트랜잭션 밖에서 끝낸다. 검증을 기다리는 동안 DB 연결을 점유하지 않는다.
        // 서명과 nonce를 검증한 소셜 계정만 회원 생성 서비스에 전달한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(
            command.provider,
            command.idToken,
            loginAttempt.nonceHash,
        )

        // 사진을 고른 경우에만 S3에서 실물을 확인한다. 이때도 DB 연결이나 회원 행 잠금을 잡지 않는다.
        val verifiedImage = command.imageId?.let { imageId ->
            val ownerHash = signUpImageOwnerHash(command.loginToken, verifiedSocialAccount)
            s3Service.verifySignUpImage(imageId, ownerHash)
        }

        // 외부 검증이 끝난 뒤에만 트랜잭션을 연다. 가입이 실패하면 로그인 시도와 사진도 함께 되돌려 다시 쓸 수 있다.
        return transactionTemplate.execute {
            loginAttemptService.consume(loginAttempt.id)
            val user = userService.signUp(verifiedSocialAccount, command.nickname)
            if (verifiedImage != null) {
                s3Service.attachSignUpImage(user.id, verifiedImage)
            }

            refreshTokenService.issueTokens(user.id)
        }
    }

    // 회원 조회와 사진 조회가 각각 SELECT 한 번이므로 별도 트랜잭션으로 묶지 않는다.
    fun getProfile(
        userId: String,
    ): UserProfileResponse {
        val user = userService.getById(userId)
        val profileImage = s3Service.getImageByTarget(ImageTargetType.PROFILE, userId)

        return UserProfileResponse.from(user, profileImage)
    }

    // 닉네임과 사진을 한 트랜잭션에서 바꾼다. 중복 닉네임이나 쓸 수 없는 사진으로 한쪽이 실패하면 모두 원래대로 남는다.
    @Transactional
    fun updateProfile(
        userId: String,
        command: UpdateProfileCommand,
    ): UserProfileResponse {
        // 사진 교체는 스스로 동시 요청을 막지 못하므로, 바꿀 것이 사진뿐이어도 회원 행을 잠가 같은 회원의 저장을 차례로 처리한다.
        // 사진 행은 회원 행 다음에 잠기고, 두 잠금 모두 이 트랜잭션이 끝날 때 풀린다.
        val user = userService.updateProfile(userId, command)

        // 교체와 초기화는 결과를 이미 안다. 닉네임만 바꾼 경우에만 현재 사진을 조회한다.
        val profileImage = when {
            command.imageId != null -> s3Service.replaceImage(userId, command.imageId, ImageTargetType.PROFILE, userId)
            command.resetImage -> {
                s3Service.detachAllImages(ImageTargetType.PROFILE, userId)
                null
            }

            else -> s3Service.getImageByTarget(ImageTargetType.PROFILE, userId)
        }

        return UserProfileResponse.from(user, profileImage)
    }

    // loginToken은 시도마다 새로 발급한 난수다. 같은 시도에서 다른 소셜 계정으로 인증하거나
    // 같은 계정이 로그인을 다시 시작해도 이전 사진을 쓸 수 없도록 두 정보를 함께 해시한다.
    private fun signUpImageOwnerHash(
        loginToken: String,
        account: VerifiedSocialAccount,
    ): String {
        return RandomTokenGenerator.hash("${account.provider.name}:$loginToken:${account.socialId}")
    }
}
