package proov.domain.verification.dto.command

import proov.domain.verification.dto.VerificationCursor

// 요청에서 형식을 확인한 커서와 한 번에 읽을 건수로 인증 목록을 조회한다. 첫 페이지는 커서가 없다.
class GetVerificationsCommand(
    val cursor: VerificationCursor?,
    val size: Int,
)
