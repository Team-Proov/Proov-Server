package proov.domain.verification.dto.command

// 요청에서 앞뒤 공백을 빼고 길이를 확인한 내용과 업로드를 마친 사진으로 대상 공약에 인증을 등록한다.
// 공약에서 선택한 인증 방식에 따라 내용과 사진 가운데 하나만 있거나 둘 다 있다.
class CreateVerificationCommand private constructor(
    val promiseId: String,
    val content: String?,
    val imageId: String?,
) {
    companion object {
        fun of(
            promiseId: String,
            content: String?,
            imageId: String?,
        ): CreateVerificationCommand {
            return CreateVerificationCommand(promiseId, content, imageId)
        }
    }
}
