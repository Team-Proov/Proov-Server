package proov.domain.verification.dto.command

// 공약 하나의 인증 내역을 한 페이지 읽는다. cursor는 직전 페이지 마지막 인증의 ID이고 첫 페이지는 null이다.
class GetPromiseVerificationsCommand(
    val promiseId: String,
    val cursor: String?,
    val size: Int,
)
