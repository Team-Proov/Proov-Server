package proov.domain.group.dto.request

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.entity.Group
import proov.global.common.validation.ValidDisplayName
import java.util.UUID

data class CreateGroupRequest(
    @field:ValidDisplayName
    val name: String,

    @field:Min(Group.MIN_CAPACITY.toLong())
    @field:Max(Group.MAX_CAPACITY.toLong())
    val capacity: Int = Group.DEFAULT_CAPACITY,

    val coverPhotoId: UUID? = null,
) {
    fun toCommand(): CreateGroupCommand {
        return CreateGroupCommand(name, capacity, coverPhotoId)
    }
}
