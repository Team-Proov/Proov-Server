package proov.domain.group.dto.command

class CreateGroupCommand(
    val name: String,
    val capacity: Int,
    val coverImageId: String?,
)
