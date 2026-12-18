package proov.domain.home.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate

// 이번 주 인증 한 건의 저장된 현지 날짜다. 회원이 시간대를 바꿔도 과거 날짜는 유지한다.
data class HomeVerificationProjection @QueryProjection constructor(
    val promiseId: String,
    val verificationDate: LocalDate,
)
