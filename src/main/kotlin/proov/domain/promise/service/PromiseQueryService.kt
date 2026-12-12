package proov.domain.promise.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.repository.PromiseRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.LocalDate

@Service
class PromiseQueryService(
    private val promiseRepository: PromiseRepository,
    private val clock: Clock,
) {
    // 같은 모임 참여자인지 확인하고 최신 설정과 누적 인증, 목표 수, 연속 인증 일수를 함께 반환한다.
    @Transactional(readOnly = true)
    fun getDetail(
        userId: String,
        promiseId: String,
    ): PromiseDetailResponse {
        val detail = promiseRepository.findVisibleDetail(promiseId, userId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        val activity = promiseRepository.summarizeActivity(promiseId, LocalDate.now(clock))

        return PromiseDetailResponse.from(detail, activity, userId)
    }
}
