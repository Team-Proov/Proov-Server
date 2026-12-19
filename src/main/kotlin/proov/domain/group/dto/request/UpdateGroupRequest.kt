package proov.domain.group.dto.request

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.UpdateGroupCommand
import proov.domain.group.entity.Group
import proov.global.common.validation.DisplayNamePolicy
import proov.global.common.validation.ValidDisplayName

data class UpdateGroupRequest(
    // 생성 요청과 같은 기준으로 원문만 100자로 제한하고, 정리한 이름의 내용은 공통 검증을 사용한다.
    @field:Size(max = DisplayNamePolicy.MAX_RAW_LENGTH)
    @field:ValidDisplayName
    val name: String,

    @field:Min(Group.MIN_CAPACITY.toLong())
    @field:Max(Group.MAX_CAPACITY.toLong())
    val capacity: Int,
) {
    fun toCommand(
        groupId: String,
    ): UpdateGroupCommand {
        return UpdateGroupCommand.of(groupId, name, capacity)
    }
}
