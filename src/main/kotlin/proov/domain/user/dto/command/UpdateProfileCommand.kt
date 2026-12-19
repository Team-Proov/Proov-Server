package proov.domain.user.dto.command

class UpdateProfileCommand private constructor(
    val nickname: String?,
    val photoId: String?,
    val resetPhoto: Boolean,
) {
    companion object {
        fun of(
            nickname: String?,
            photoId: String?,
            resetPhoto: Boolean,
        ): UpdateProfileCommand {
            return UpdateProfileCommand(nickname, photoId, resetPhoto)
        }
    }
}
