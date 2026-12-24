package proov.domain.verification.dto.response

import proov.domain.promise.dto.projection.PromiseAuthorProjection
import proov.domain.verification.dto.projection.VerificationProjection
import proov.global.common.pagination.CursorPage

// 공약 인증 내역 조회 API의 응답이다. 공약 하나의 인증을 최근 순으로 한 페이지 담는다.
class PromiseVerificationListResponse private constructor(
    // 카드마다 같은 공약 작성자가 보인다. 작성자가 조회한 회원이면 앱이 닉네임 뒤에 "(나)"를 붙인다.
    val authorNickname: String,
    val isMine: Boolean,
    val records: List<VerificationResponse>,
    // 다음 페이지를 읽을 때 cursor로 보내는 값이다. 마지막 페이지면 null이다.
    val nextCursor: String?,
) {
    companion object {
        fun from(
            promiseAuthor: PromiseAuthorProjection,
            viewerUserId: String,
            verificationPage: CursorPage<VerificationProjection>,
        ): PromiseVerificationListResponse {
            return PromiseVerificationListResponse(
                authorNickname = promiseAuthor.nickname,
                isMine = promiseAuthor.userId == viewerUserId,
                records = verificationPage.items.map(VerificationResponse::from),
                nextCursor = verificationPage.nextCursor,
            )
        }
    }
}
