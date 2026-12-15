package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.VerificationCheerCount
import proov.domain.verification.dto.VerificationDetail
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

    @field:Schema(description = "요청한 회원이 이 인증의 작성자인지 여부. 친구의 인증이면 응원 보내기 버튼을 표시")
    val isMine: Boolean,

    @field:Schema(description = "글 인증 내용. 사진만 선택한 공약의 인증이면 null")
    val content: String?,

    @field:Schema(description = "인증 사진. 글만 선택한 공약의 인증이면 null")
    val photo: PhotoResponse?,

    val verifiedAt: Instant,

    @field:Schema(description = "인증한 순간 작성자의 시간대로 정해 저장한 날짜")
    val verifiedOn: LocalDate,

    @field:Schema(description = "이 인증이 받은 응원의 유형별 건수. 받은 응원이 없으면 빈 목록")
    val cheers: List<VerificationCheerResponse>,
) {
    companion object {
        fun from(
            detail: VerificationDetail,
            cheerCounts: List<VerificationCheerCount>,
            photo: PhotoResponse?,
            viewerId: String,
        ): VerificationDetailResponse {
            return VerificationDetailResponse(
                verificationId = detail.verificationId,
                promiseId = detail.promiseId,
                promiseTitle = detail.promiseTitle,
                groupId = detail.groupId,
                groupName = detail.groupName,
                ownerNickname = detail.ownerNickname,
                isMine = detail.ownerId == viewerId,
                content = detail.content,
                photo = photo,
                verifiedAt = detail.verifiedAt,
                verifiedOn = detail.verifiedOn,
                cheers = cheerCounts.map { VerificationCheerResponse.from(it) },
            )
        }
    }
}
