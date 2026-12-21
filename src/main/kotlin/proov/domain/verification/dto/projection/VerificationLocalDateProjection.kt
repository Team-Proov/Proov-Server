package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate

// 인증 한 건의 저장된 작성자 날짜다. 회원이 시간대를 바꿔도 과거 날짜는 유지한다.
data class VerificationLocalDateProjection @QueryProjection constructor(
    val promiseId: String,
    val authorLocalDate: LocalDate,
)
