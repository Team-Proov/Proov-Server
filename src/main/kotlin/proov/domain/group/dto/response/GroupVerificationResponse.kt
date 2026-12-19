package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import java.time.Instant
import java.time.LocalDate

@Schema(description = "모임 상세의 오늘의 인증 카드")
class GroupVerificationResponse private constructor(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,

    @field:Schema(description = "인증한 멤버의 닉네임")
    val authorNickname: String,


    @field:Schema(description = "인증 내용. 사진만 올린 인증은 null")
    val content: String?,
    val recordedAtUtc: Instant,
    val authorLocalDate: LocalDate,
) {
    companion object {
        fun from(
            verificationRecord: GroupVerificationRecordProjection,
        ): GroupVerificationResponse {
            return GroupVerificationResponse(
                verificationId = verificationRecord.verificationId,
                promiseId = verificationRecord.promiseId,
                promiseTitle = verificationRecord.promiseTitle,
                authorNickname = verificationRecord.authorNickname,
                content = verificationRecord.content,
                recordedAtUtc = verificationRecord.recordedAtUtc,
                authorLocalDate = verificationRecord.authorLocalDate,
            )
        }
    }
}
