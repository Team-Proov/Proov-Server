package proov.domain.verification.dto.command

// 내가 인증을 남긴 공약 묶음을 한 페이지 읽는다. cursor는 직전 페이지 마지막 공약의 최신 인증 ID이고 첫 페이지는 null이다.
// size는 한 페이지의 공약 수, recordSize는 공약마다 함께 읽을 인증 수다.
class GetMyVerificationsCommand(
    val cursor: String?,
    val size: Int,
    val recordSize: Int,
)
