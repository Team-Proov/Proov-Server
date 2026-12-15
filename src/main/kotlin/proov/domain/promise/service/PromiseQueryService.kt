package proov.domain.promise.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.PromiseActivity
import proov.domain.promise.dto.VisiblePromise
import proov.domain.promise.repository.PromiseRepository
import proov.domain.verification.policy.VerificationStreakPolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.LocalDate

@Service
class PromiseQueryService(
    private val promiseRepository: PromiseRepository,
) {
    // 같은 모임 참여자인지 확인하고 최신 설정과 모임, 작성자 정보를 반환한다. 모임 밖 회원과 없는 공약은 같은 오류로 응답한다.
    @Transactional(readOnly = true)
    fun getVisiblePromise(
        viewerId: String,
        promiseId: String,
    ): VisiblePromise {
        return promiseRepository.findVisibleDetail(promiseId, viewerId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 누적 인증 수와 현재 연속 인증 일수를 계산한다. 날짜는 인증할 때 저장한 값을 읽고, 오늘은 파사드가 작성자 시간대로 정해 넘긴다.
    @Transactional(readOnly = true)
    fun getActivity(
        promiseId: String,
        today: LocalDate,
    ): PromiseActivity {
        val verificationCountsByDate = promiseRepository.countVerificationsByVerifiedOn(promiseId)

        // 같은 날 여러 번 인증해도 연속 일수는 하루로 세고, 누적 인증 수는 설정을 바꾸기 전 기록까지 모두 센다.
        return PromiseActivity(
            verificationCountsByDate.values.sum(),
            VerificationStreakPolicy.currentStreakDays(verificationCountsByDate.keys, today),
        )
    }
}
