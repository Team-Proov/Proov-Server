package proov.domain.user.dto.command

class UpdateProfileCommand private constructor(
    val nickname: String?,
    val imageId: String?,
    val resetImage: Boolean,
) {
    companion object {
        fun of(
            nickname: String?,
            imageId: String?,
            resetImage: Boolean,
        ): UpdateProfileCommand {
            return UpdateProfileCommand(nickname, imageId, resetImage)
        }
    }
}
