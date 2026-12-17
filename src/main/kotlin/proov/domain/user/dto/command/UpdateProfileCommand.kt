package proov.domain.user.dto.command

class UpdateProfileCommand private constructor(
    val nickname: String,
) {
    companion object {
        fun of(
            nickname: String,
        ): UpdateProfileCommand {
            return UpdateProfileCommand(nickname)
        }
    }
}
