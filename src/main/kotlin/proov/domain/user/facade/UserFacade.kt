package proov.domain.user.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.LoginAttemptService
import proov.domain.group.service.GroupService
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.dto.response.MyProfileResponse
import proov.domain.user.service.UserService

// 회원가입의 소셜 계정 검증과 내 프로필의 회원 정보, 모임 수 조회를 연결한다.
@Component
class UserFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val loginAttemptService: LoginAttemptService,
) {
    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 로그인에서 남겨 둔 미가입 계정의 로그인 시도가 아직 유효한지 확인한다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 외부 공개키 조회는 DB 트랜잭션 밖에서 끝낸다. 회원가입 메서드에 트랜잭션을 걸지 않는 이유다.
        // 서명과 nonce를 검증한 소셜 계정만 회원 생성 서비스에 전달한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(
            command.provider,
            command.idToken,
            loginAttempt.nonceHash,
        )

        return userService.signUp(verifiedSocialAccount, command.nickname, loginAttempt.id)
    }

    // 마이페이지에서 회원 정보와 현재 참여 중인 모임 수를 함께 조회한다.
    @Transactional(readOnly = true)
    fun getMyProfile(
        userId: String,
    ): MyProfileResponse {
        val user = userService.getById(userId)
        val groupCounts = groupService.countJoinedGroups(userId)

        return MyProfileResponse.from(user, groupCounts.ongoingGroupCount)
    }
}
