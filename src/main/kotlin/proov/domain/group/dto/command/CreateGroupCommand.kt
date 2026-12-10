package proov.domain.group.dto.command

import java.util.UUID

class CreateGroupCommand private constructor(
    val name: String,
    val capacity: Int,
    val coverPhotoId: UUID?,
) {
    companion object {
        fun of(
            name: String,
            capacity: Int,
            coverPhotoId: UUID? = null,
        ): CreateGroupCommand {
            return CreateGroupCommand(name, capacity, coverPhotoId)
        }
    }
}
