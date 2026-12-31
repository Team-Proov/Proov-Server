package proov.domain.user.dto.command

import proov.domain.user.enums.SocialProvider

class SignUpCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val nickname: String,
    val loginToken: String,
    val imageId: String?,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            nickname: String,
            loginToken: String,
            imageId: String?,
        ): SignUpCommand {
            return SignUpCommand(provider, idToken, nickname, loginToken, imageId)
        }
    }
}
