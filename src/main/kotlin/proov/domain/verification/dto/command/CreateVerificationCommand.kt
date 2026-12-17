package proov.domain.verification.dto.command

// 요청에서 앞뒤 공백을 빼고 길이를 확인한 내용으로 대상 공약에 인증을 등록한다.
class CreateVerificationCommand(
    val promiseId: String,
    val content: String,
)
