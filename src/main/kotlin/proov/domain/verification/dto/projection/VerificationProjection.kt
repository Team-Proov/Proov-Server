package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.Instant
import java.time.LocalDate

// 인증 한 건과 그 인증이 받은 응원의 유형별 건수를 한 번의 조회로 읽은 결과다.
// 공약 인증 내역과 나의 인증 기록이 같은 모양으로 쓴다.
data class VerificationProjection @QueryProjection constructor(
    val verificationId: String,
    val promiseId: String,

    // 사진만 고른 공약의 인증은 내용이 없어 null이다.
    val content: String?,
    val recordedAt: Instant,
    val verificationDate: LocalDate,
    val cheers: List<VerificationCheerCountProjection>,
) {
    // 유형과 관계없이 조회한 회원이 한 번이라도 보냈으면 true다.
    val cheered: Boolean
        get() = cheers.any { it.viewerCount > 0 }
}
