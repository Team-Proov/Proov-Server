package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.Instant

// 나의 인증 기록에서 공약 하나의 묶음 머리에 표시할 값이다. 인증을 한 건 이상 남긴 내 공약마다 한 행이다.
data class MyPromiseVerificationSummaryProjection @QueryProjection constructor(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
    val latestRecordedAtUtc: Instant,
    // 이 공약의 가장 최근 인증 ID다. 공약 묶음을 최근 인증 순으로 정렬하고 다음 페이지의 커서로 쓴다.
    val latestVerificationId: String,
)
