package proov.domain.group.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.JoinGroupCommand
import proov.domain.group.policy.InviteCodePolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 입장 버튼을 눌렀을 때 현재 입장 조건을 검사할 초대 코드를 보낸다.
class JoinGroupRequest(
    @field:NotBlank
    @field:Size(max = InviteCodePolicy.MAX_INPUT_LENGTH)
    val inviteCode: String,
) {
    fun toCommand(
        groupId: String,
    ): JoinGroupCommand {
        val normalizedCode = InviteCodePolicy.normalizeInput(inviteCode)
            ?: throw CustomException(ErrorCode.INVALID_INPUT)

        return JoinGroupCommand(groupId, normalizedCode)
    }
}
