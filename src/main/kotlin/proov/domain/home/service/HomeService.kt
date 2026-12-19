package proov.domain.home.service

import org.springframework.stereotype.Service
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection
import proov.domain.home.enums.OnboardingStep
import proov.domain.home.repository.HomeRepository
import java.time.LocalDate

@Service
class HomeService(
    private val homeRepository: HomeRepository,
) {
    fun getWeeklyPromises(
        userId: String,
        thisWeek: ClosedRange<LocalDate>,
    ): List<HomePromiseProjection> {
        return homeRepository.findWeeklyPromises(userId, thisWeek.start, thisWeek.endInclusive)
    }

    fun getWeeklyVerifications(
        promiseIds: List<String>,
        thisWeek: ClosedRange<LocalDate>,
    ): List<HomeVerificationProjection> {
        // 대상 공약이 없으면 인증 조회도 생략한다.
        if (promiseIds.isEmpty()) {
            return emptyList()
        }

        return homeRepository.findWeeklyVerifications(promiseIds, thisWeek.start, thisWeek.endInclusive)
    }

    fun getNextOnboardingStep(
        userId: String,
        onboardingCompleted: Boolean,
    ): OnboardingStep? {
        // 첫 인증으로 온보딩을 마친 회원에게는 이후 모임을 나가거나 공약이 끝나도 다시 안내하지 않는다.
        if (onboardingCompleted) {
            return null
        }

        if (!homeRepository.existsOngoingGroupMember(userId)) {
            return OnboardingStep.JOIN_GROUP
        }

        if (!homeRepository.existsPromiseInOngoingGroup(userId)) {
            return OnboardingStep.CREATE_PROMISE
        }

        return OnboardingStep.VERIFY_PROMISE
    }
}
