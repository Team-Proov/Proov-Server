package proov.domain.promise.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.service.PromiseQueryService
import proov.domain.user.service.UserService
import java.time.Clock
import java.time.ZoneId

@Component
class PromiseQueryFacade(
    private val userService: UserService,
    private val promiseQueryService: PromiseQueryService,
    private val clock: Clock,
) {
    // 회원 확인과 공약 조회를 연결한다. 읽기 요청에는 모임이나 공약 행의 쓰기 잠금을 사용하지 않는다.
    @Transactional(readOnly = true)
    fun getPromiseDetail(
        userId: String,
        promiseId: String,
    ): PromiseDetailResponse {
        // 조회하는 사이 자정이 지나도 요청에 진입한 시각으로 연속 인증의 오늘을 정한다.
        val requestedAt = clock.instant()
        userService.getById(userId)
        val visiblePromise = promiseQueryService.getVisiblePromise(userId, promiseId)

        // 연속 인증의 오늘은 조회한 회원이 아닌 공약 작성자의 시간대로 정한다. 지난 인증의 날짜는 인증할 때 저장한 값을 읽는다.
        val today = requestedAt.atZone(visiblePromise.ownerTimeZone ?: DEFAULT_TIME_ZONE).toLocalDate()
        val activity = promiseQueryService.getActivity(promiseId, today)

        return PromiseDetailResponse.from(visiblePromise, activity, userId)
    }

    companion object {
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
