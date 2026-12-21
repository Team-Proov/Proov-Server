package proov.domain.home.service

import org.springframework.stereotype.Service
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection
import proov.domain.home.repository.HomeRepository
import java.time.LocalDate

@Service
class HomeService(
    private val homeRepository: HomeRepository,
) {
    fun getPromises(
        userId: String,
        period: ClosedRange<LocalDate>,
    ): List<HomePromiseProjection> {
        return homeRepository.findPromises(userId, period.start, period.endInclusive)
    }

    fun getVerifications(
        promiseIds: List<String>,
        period: ClosedRange<LocalDate>,
    ): List<HomeVerificationProjection> {
        // 대상 공약이 없으면 인증 조회도 생략한다.
        if (promiseIds.isEmpty()) {
            return emptyList()
        }

        return homeRepository.findVerifications(promiseIds, period.start, period.endInclusive)
    }

    fun getUserVerifications(
        userId: String,
        period: ClosedRange<LocalDate>,
    ): List<HomeVerificationProjection> {
        return homeRepository.findUserVerifications(userId, period.start, period.endInclusive)
    }
}
