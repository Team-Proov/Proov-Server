package proov.domain.group.dto.command

import java.util.UUID

class CreateGroupCommand(
    val name: String,
    val capacity: Int,
    val coverPhotoId: UUID? = null,
)
