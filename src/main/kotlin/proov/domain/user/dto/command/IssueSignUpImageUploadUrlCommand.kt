package proov.domain.user.dto.command

import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.user.enums.SocialProvider

// 가입에 사용할 소셜 인증 정보와 직접 업로드할 사진의 조건이다.
class IssueSignUpImageUploadUrlCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val loginToken: String,
    val upload: IssueImageUploadUrlCommand,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            loginToken: String,
            upload: IssueImageUploadUrlCommand,
        ): IssueSignUpImageUploadUrlCommand {
            return IssueSignUpImageUploadUrlCommand(provider, idToken, loginToken, upload)
        }
    }
}
