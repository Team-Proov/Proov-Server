package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.Instant
import java.time.LocalDate

// 모임 상세의 인증 카드 한 장이다. 인증이 속한 공약의 제목과 작성자 닉네임을 함께 담는다.
data class GroupVerificationRecordProjection @QueryProjection constructor(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val authorNickname: String,
    val content: String,
    val recordedAt: Instant,
    val verificationDate: LocalDate,
    val cheered: Boolean,
)
