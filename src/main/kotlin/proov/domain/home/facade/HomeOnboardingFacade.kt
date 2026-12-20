package proov.domain.home.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService

// 회원의 온보딩 완료 여부와 모임, 공약 상태를 모아 홈에서 이어서 안내할 단계를 정한다.
@Component
class HomeOnboardingFacade(
    private val userService: UserService,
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
}
