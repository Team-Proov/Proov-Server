package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.projection.MyPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.VerificationProjection
import proov.global.common.pagination.CursorPage
import java.time.Instant

// 나의 인증 기록 조회 API의 응답이다. 내가 인증을 남긴 공약을 최근에 인증한 순서로 한 페이지 담는다.
class MyVerificationListResponse private constructor(
    val promises: List<PromiseVerifications>,

    // 다음 공약 묶음을 읽을 때 cursor로 보내는 값이다. 마지막 페이지면 null이다.
    val nextCursor: String?,
) {
    companion object {
        // summaryPage는 공약 묶음의 머리 정보이고, verificationPages는 공약 ID별로 함께 읽은 최신 인증 페이지다.
        fun from(
            summaryPage: CursorPage<MyPromiseVerificationSummaryProjection>,
            verificationPages: Map<String, CursorPage<VerificationProjection>>,
            photos: Map<String, List<PhotoResponse>>,
        ): MyVerificationListResponse {
            val promises = summaryPage.items.map { summary ->
                PromiseVerifications.of(
                    summary,
                    verificationPages[summary.promiseId],
                    photos,
                )
            }

            return MyVerificationListResponse(promises, summaryPage.nextCursor)
        }
    }

    // 공약 하나의 묶음이다. 이 응답 안에서만 쓰므로 따로 파일을 두지 않는다.
    class PromiseVerifications private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val groupId: String,
        val groupName: String,
        val verificationCount: Long,
        val latestRecordedAtUtc: Instant,
        val records: List<VerificationResponse>,

        // 이 공약의 다음 인증을 읽을 때 공약 인증 내역 조회 API의 cursor로 보내는 값이다. 더 없으면 null이다.
        val nextRecordsCursor: String?,
    ) {
        companion object {
            fun of(
                summary: MyPromiseVerificationSummaryProjection,
                verificationPage: CursorPage<VerificationProjection>?,
                photos: Map<String, List<PhotoResponse>>,
            ): PromiseVerifications {
                // 요약을 읽은 직후 인증이 모두 삭제되면 페이지가 없을 수 있다. 그때는 빈 목록으로 응답한다.
                // 인증 한 건에는 사진을 한 장만 붙인다. 사진이 없는 인증은 photos에 없어 null이 된다.
                val records = verificationPage?.items.orEmpty().map { verification ->
                    VerificationResponse.from(
                        verification,
                        photos[verification.verificationId]?.firstOrNull(),
                    )
                }

                return PromiseVerifications(
                    promiseId = summary.promiseId,
                    promiseTitle = summary.promiseTitle,
                    groupId = summary.groupId,
                    groupName = summary.groupName,
                    verificationCount = summary.verificationCount,
                    latestRecordedAtUtc = summary.latestRecordedAtUtc,
                    records = records,
                    nextRecordsCursor = verificationPage?.nextCursor,
                )
            }
        }
    }
}
