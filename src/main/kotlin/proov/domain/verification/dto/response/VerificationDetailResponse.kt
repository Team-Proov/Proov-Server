package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.dto.response.ImageResponse
import proov.domain.verification.dto.projection.VerificationDetailProjection
import java.time.Instant
import java.time.LocalDate

// 인증 한 건을 직접 열었을 때 보여 주는 인증 내용과 공약, 모임, 작성자, 받은 응원이다.
class VerificationDetailResponse private constructor(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val ownerNickname: String,

    @field:Schema(description = "작성자 프로필 사진. 설정하지 않았으면 null이며 앱이 기본 이미지를 표시")
    val ownerProfileImage: ImageResponse?,

    @field:Schema(description = "요청한 회원이 인증 작성자인지 여부")
    val isMine: Boolean,

    @field:Schema(description = "인증 내용. 사진만 선택한 공약의 인증은 null")
    val content: String?,

    @field:Schema(description = "인증 사진. 사진이 없는 인증은 null")
    val image: ImageResponse?,

    val recordedAtUtc: Instant,

    @field:Schema(description = "인증한 순간 작성자의 시간대로 정해 저장한 날짜")
    val authorLocalDate: LocalDate,

    @field:Schema(description = "이 인증이 받은 응원의 유형별 건수. 받은 응원이 없으면 빈 목록")
    val cheers: List<VerificationCheerCountResponse>,

    @field:Schema(description = "요청한 회원이 이 인증에 응원을 보낸 적이 있는지 여부")
    val cheered: Boolean,
) {
    companion object {
        fun from(
            detail: VerificationDetailProjection,
            viewerId: String,
            image: ImageResponse?,
            ownerProfileImage: ImageResponse?,
        ): VerificationDetailResponse {
            return VerificationDetailResponse(
                verificationId = detail.verificationId,
                promiseId = detail.promiseId,
                promiseTitle = detail.promiseTitle,
                groupId = detail.groupId,
                groupName = detail.groupName,
                ownerNickname = detail.ownerNickname,
                ownerProfileImage = ownerProfileImage,
                isMine = detail.ownerId == viewerId,
                content = detail.content,
                image = image,
                recordedAtUtc = detail.recordedAtUtc,
                authorLocalDate = detail.authorLocalDate,
                cheers = VerificationCheerCountResponse.listFrom(detail.cheers),
                cheered = detail.cheered,
            )
        }
    }
}
