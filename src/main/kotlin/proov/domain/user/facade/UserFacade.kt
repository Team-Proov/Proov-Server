package proov.domain.user.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.LoginAttemptService
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.dto.response.UserProfileResponse
import proov.domain.user.entity.User
import proov.domain.user.service.UserService

@Component
class UserFacade(
    private val userService: UserService,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val loginAttemptService: LoginAttemptService,
    private val photoAttachmentService: PhotoAttachmentService,
) {
    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 로그인에서 남겨 둔 미가입 계정의 로그인 시도가 아직 유효한지 확인한다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 외부 공개키 조회는 DB 트랜잭션 밖에서 끝낸다. 파사드에 트랜잭션을 걸지 않는 이유다.
        // 서명과 nonce를 검증한 소셜 계정만 회원 생성 서비스에 전달한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken, loginAttempt.nonceHash)

        return userService.signUp(verifiedSocialAccount, command.nickname, loginAttempt.id)
    }

    // 회원 조회와 사진 조회가 각각 SELECT 한 번이므로 별도 트랜잭션으로 묶지 않는다.
    fun getProfile(
        userId: String,
    ): UserProfileResponse {
        val user = userService.getById(userId)

        return toProfileResponse(user)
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

        // 새 사진을 연결하면 이전 사진은 정리 대상이 된다. 기본 이미지 복귀는 연결된 사진만 분리한다.
        // 남의 사진, 완료 확인 전 사진, 다른 대상에 쓴 사진은 사진 서비스가 거절하고 닉네임 변경도 함께 롤백된다.
        if (command.photoId != null) {
            photoAttachmentService.replaceSingle(userId, command.photoId, PhotoTargetType.PROFILE, userId)
        } else if (command.resetPhoto) {
            photoAttachmentService.detachAll(PhotoTargetType.PROFILE, userId)
        }

        return toProfileResponse(user)
    }

    // 프로필 사진은 한 장만 갖는다. 연결된 사진이 없으면 null로 두어 앱이 기본 이미지를 그리게 한다.
    private fun toProfileResponse(
        user: User,
    ): UserProfileResponse {
        val profilePhoto = photoAttachmentService.readByTargets(PhotoTargetType.PROFILE, listOf(user.id))[user.id]?.firstOrNull()

        return UserProfileResponse.from(user, profilePhoto)
    }
}
