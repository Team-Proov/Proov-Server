package proov.domain.user.dto.command

import proov.domain.user.enums.SocialProvider
import java.time.ZoneId

class SignUpCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val nickname: String,
    val loginToken: String,
    val timeZone: ZoneId?,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            nickname: String,
            loginToken: String,
            timeZone: ZoneId?,
        ): SignUpCommand {
            return SignUpCommand(provider, idToken, nickname, loginToken, timeZone)
        }
    }
}
