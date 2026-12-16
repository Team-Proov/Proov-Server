package proov.domain.verification.dto.projection

import proov.global.common.pagination.CursorPage

// 저장소에서 한 페이지의 공약 요약과 공약별 인증 페이지를 결합한 조회 결과다.
class PromiseVerificationsProjection(
    val summary: PromiseVerificationSummaryProjection,
    val records: CursorPage<VerificationRecordProjection>,
)
