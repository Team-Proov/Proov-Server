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

    fun getUserVerifications(
        userId: String,
        period: ClosedRange<LocalDate>,
    ): List<HomeVerificationProjection> {
        return homeRepository.findUserVerifications(userId, period.start, period.endInclusive)
    }
}
