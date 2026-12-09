package proov.domain.group.dto.command

class CreateGroupCommand private constructor(
    val name: String,

    val capacity: Int,
) {
    companion object {
        fun of(
            name: String,
            capacity: Int,
        ): CreateGroupCommand {
            return CreateGroupCommand(
                name,
                capacity,
            )
        }
    }
}
