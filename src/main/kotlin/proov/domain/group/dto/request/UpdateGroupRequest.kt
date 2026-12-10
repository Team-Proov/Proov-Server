package proov.domain.group.dto.request

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import proov.domain.group.entity.Group
import proov.domain.group.model.GroupCoverPhotoChange
import proov.domain.group.validation.ValidGroupName

data class UpdateGroupRequest(
    @field:ValidGroupName
    val name: String,

    @field:Min(Group.MIN_CAPACITY.toLong())
    @field:Max(Group.MAX_CAPACITY.toLong())
    val capacity: Int,

    val coverPhoto: GroupCoverPhotoChange? = null,
)
