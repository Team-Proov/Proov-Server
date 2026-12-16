package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.entity.SocialCredential
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 외부 검증이 끝난 뒤 회원 조회와 생성의 DB 트랜잭션을 담당한다.
@Service
class AuthService(
    private val userService: UserService,
    private val refreshTokenService: RefreshTokenService,
    private val loginAttemptService: LoginAttemptService,
    private val socialUnlinkService: SocialUnlinkService,
    private val socialCredentialRepository: SocialCredentialRepository,
) {
    @Transactional
    fun login(
        identity: VerifiedSocialAccount,
        appleCredential: AppleCredential?,
    ): TokenResponse {
        // AuthFacade가 가입 여부를 확인하고 로그인 시도를 사용 처리한 사이에 회원이 사라진 경우다.
        // 시도는 이미 사용했으므로 앱이 로그인 시작부터 다시 진행하도록 안내한다.
        val user = userService.findBySocialAccountForUpdate(identity.provider, identity.socialId)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)

        // Apple은 로그인할 때마다 새로 교환한 재발급 토큰으로 바꿔 둔다. 회원탈퇴 때 가장 최근 토큰의 폐기를 요청한다.
        if (appleCredential != null) {
            saveAppleCredential(user.id, appleCredential)
        }

        return refreshTokenService.issueTokens(user.id)
    }

    @Transactional
    fun signUp(
        identity: VerifiedSocialAccount,
        nickname: String,
        loginAttemptId: String,
        appleCredential: AppleCredential?,
    ): TokenResponse {
        // 로그인 시도의 사용 처리를 가입 트랜잭션에 묶는다. 닉네임 오류나 중복으로 가입이 롤백되면 사용 처리도 되돌아가
        // 앱이 같은 소셜 인증 정보로 닉네임만 고쳐 다시 제출할 수 있다.
        loginAttemptService.consume(loginAttemptId)

        // 탈퇴한 계정의 소셜 연결 해제가 끝나기 전에는 같은 계정으로 다시 가입할 수 없다.
        socialUnlinkService.validateUnlinkCompleted(identity.provider, identity.socialId)

        // 토큰 발급에 실패하면 회원 생성도 롤백해 반쪽 가입을 막는다.
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname)
        if (appleCredential != null) {
            saveAppleCredential(registeredUser.id, appleCredential)
        }

        return refreshTokenService.issueTokens(registeredUser.id)
    }

    // 로그인 시도를 사용 처리하기 전에 가입 여부만 확인한다. 미가입 계정의 시도는 회원가입 때까지 남겨 둬야 한다.
    @Transactional(readOnly = true)
    fun isRegistered(
        identity: VerifiedSocialAccount,
    ): Boolean {
        // 탈퇴한 계정의 연결 해제가 남아 있으면 프로필 입력으로 안내하지 않고 여기서 409로 알린다.
        socialUnlinkService.validateUnlinkCompleted(identity.provider, identity.socialId)

        return userService.findBySocialAccount(identity.provider, identity.socialId) != null
    }

    // Apple 인가 코드는 한 번만 교환할 수 있다. 가입이 거절될 것이 분명한 경우를 교환 전에 걸러 코드를 헛되이 쓰지 않게 한다.
    // 동시에 들어온 가입과의 닉네임 충돌은 가입 트랜잭션의 DB 제약이 다시 확인한다.
    @Transactional(readOnly = true)
    fun validateAppleSignUp(
        identity: VerifiedSocialAccount,
        nickname: String,
    ) {
        socialUnlinkService.validateUnlinkCompleted(identity.provider, identity.socialId)
        if (!userService.isNicknameAvailable(nickname)) {
            throw CustomException(ErrorCode.NICKNAME_TAKEN)
        }
    }

    private fun saveAppleCredential(
        userId: String,
        appleCredential: AppleCredential,
    ) {
        val socialCredential = socialCredentialRepository.findByUserIdAndClientId(userId, appleCredential.clientId)

        // 같은 앱으로 처음 로그인한 회원은 새로 저장하고, 다시 로그인한 회원은 최근 토큰으로 교체한다.
        if (socialCredential == null) {
            socialCredentialRepository.save(SocialCredential.create(userId, appleCredential))
        } else {
            socialCredential.replaceRefreshToken(appleCredential)
        }
    }
}
