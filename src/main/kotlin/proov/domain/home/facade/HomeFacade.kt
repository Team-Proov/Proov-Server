package proov.domain.home.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService

// 홈 화면의 조회를 회원, 모임, 공약 서비스에 연결한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
) {
    @Transactional(readOnly = true)
    fun getOnboarding(
        userId: String,
    ): OnboardingResponse {
        val user = userService.getById(userId)

        // 한 번 마친 단계는 다시 안내하지 않는다. 그래서 지금 상태가 아니라 모임에 들어가고 공약을 만든 이력을 본다.
        val nextOnboardingStep = when {
            user.onboardingCompleted -> null
            !groupService.hasEverJoinedGroup(userId) -> OnboardingStep.JOIN_OR_CREATE_GROUP
            !promiseService.hasEverCreatedPromise(userId) -> OnboardingStep.CREATE_FIRST_PROMISE
            else -> OnboardingStep.MAKE_FIRST_VERIFICATION
        }

        return OnboardingResponse.of(nextOnboardingStep)
    }
}
