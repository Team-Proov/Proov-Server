package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.projection.PromiseAuthorProjection
import proov.domain.s3.dto.response.ImageResponse
import proov.domain.verification.dto.projection.VerificationProjection
import proov.global.common.pagination.CursorPage

// 공약 인증 내역 조회 API의 응답이다. 공약 하나의 인증을 최근 순으로 한 페이지 담는다.
class PromiseVerificationListResponse private constructor(
    // 한 공약의 인증은 모두 작성자가 같으므로 닉네임, 프로필 사진과 내 인증 여부를 페이지마다 한 번만 내려준다.
    val authorNickname: String,
    val authorProfileImage: ImageResponse?,
    val isMine: Boolean,

    @field:Schema(description = "이 공약에서 삭제되지 않은 전체 인증 수. 페이지 범위나 달성률 계산의 하루 및 주간 상한을 적용하지 않는다")
    val verificationCount: Long,

    val records: List<VerificationResponse>,

    // 다음 페이지를 읽을 때 cursor로 보내는 값이다. 마지막 페이지면 null이다.
    val nextCursor: String?,
) {
    companion object {
        // 조회한 회원과 공약 작성자를 비교해 내 인증 여부를 정한다. 빈 페이지에서도 작성자와 전체 건수는 유지한다.
        fun from(
            promiseAuthor: PromiseAuthorProjection,
            viewerUserId: String,
            authorProfileImage: ImageResponse?,
            verificationCount: Long,
            verificationPage: CursorPage<VerificationProjection>,
            images: Map<String, ImageResponse>,
        ): PromiseVerificationListResponse {
            // 사진이 없는 인증은 images에 없어 null이 된다.
            val records = verificationPage.items.map { verification ->
                VerificationResponse.from(
                    verification,
                    images[verification.verificationId],
                )
            }

            return PromiseVerificationListResponse(
                authorNickname = promiseAuthor.nickname,
                authorProfileImage = authorProfileImage,
                isMine = promiseAuthor.userId == viewerUserId,
                verificationCount = verificationCount,
                records = records,
                nextCursor = verificationPage.nextCursor,
            )
        }
    }
}
