package proov.domain.verification.dto

import java.time.Instant
import java.time.LocalDate

// 인증 상세 화면에 필요한 인증 한 건과 공약, 모임, 작성자 정보다. 조회한 회원이 같은 모임에 참여 중일 때만 읽힌다.
data class VerificationDetail(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val ownerId: String,
    val ownerNickname: String,
    val content: String?,
    val verifiedAt: Instant,
    val verifiedOn: LocalDate,
)
