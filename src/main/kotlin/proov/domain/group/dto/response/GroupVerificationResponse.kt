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

    val content: String,
    val recordedAt: Instant,
    val verificationDate: LocalDate,
    @field:Schema(description = "요청한 회원이 이 인증에 응원을 보낸 적이 있는지 여부")
    val cheered: Boolean,
) {
    companion object {
        fun from(
            verificationRecord: GroupVerificationRecordProjection,
            cheered: Boolean = false,
        ): GroupVerificationResponse {
            return GroupVerificationResponse(
                verificationId = verificationRecord.verificationId,
                promiseId = verificationRecord.promiseId,
                promiseTitle = verificationRecord.promiseTitle,
                authorNickname = verificationRecord.authorNickname,
                content = verificationRecord.content,
                recordedAt = verificationRecord.recordedAt,
                verificationDate = verificationRecord.verificationDate,
                cheered = cheered,
            )
        }
    }
}
