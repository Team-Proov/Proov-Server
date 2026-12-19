package proov.domain.user.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.LoginAttemptService
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.dto.response.OnboardingResponse
import proov.domain.user.enums.OnboardingStep
import proov.domain.user.service.UserService

@Component
class UserFacade(
    private val userService: UserService,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val loginAttemptService: LoginAttemptService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
) {
    @Transactional(readOnly = true)
    fun getOnboarding(
        userId: String,
    ): OnboardingResponse {
        val user = userService.getById(userId)

        // 첫 인증으로 온보딩을 마친 회원에게는 이후 모임을 나가거나 공약이 끝나도 다시 안내하지 않는다.
        val nextOnboardingStep = when {
            user.onboardingCompleted -> null
            !groupService.hasOngoingGroup(userId) -> OnboardingStep.JOIN_GROUP
            !promiseService.hasPromiseInOngoingGroup(userId) -> OnboardingStep.CREATE_PROMISE
            else -> OnboardingStep.VERIFY_PROMISE
        }

        return OnboardingResponse.of(nextOnboardingStep)
    }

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
}
