package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate

// 공약 하나가 하루에 받은 인증 수다. 달성률에 하루 목표와 주간 목표 상한을 적용하는 데 쓴다.
// 날짜는 인증할 때 저장한 작성자 날짜라 회원 시간대가 바뀌어도 옮겨지지 않는다.
data class PromiseDailyVerificationCountProjection @QueryProjection constructor(
    val promiseId: String,
    val authorLocalDate: LocalDate,
    val verificationCount: Long,
)
