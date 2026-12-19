package proov.domain.group.dto.response

import proov.domain.s3.dto.response.PhotoResponse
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
    val recordedAtUtc: Instant,
    val authorLocalDate: LocalDate,

    @field:Schema(description = "인증 사진. 사진이 없으면 null")
    val photo: PhotoResponse?,
) {
    companion object {
        fun from(
            verificationRecord: GroupVerificationRecordProjection,
            photo: PhotoResponse?,
        ): GroupVerificationResponse {
            return GroupVerificationResponse(
                verificationId = verificationRecord.verificationId,
                promiseId = verificationRecord.promiseId,
                promiseTitle = verificationRecord.promiseTitle,
                authorNickname = verificationRecord.authorNickname,
                content = verificationRecord.content,
                recordedAtUtc = verificationRecord.recordedAtUtc,
                authorLocalDate = verificationRecord.authorLocalDate,
                photo = photo,
            )
        }
    }
}
