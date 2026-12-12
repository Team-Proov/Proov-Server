package proov.domain.group.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.InviteCodeCommand
import proov.domain.group.dto.command.GroupInvitationCommand

// 초대 코드는 URL이나 자동 toString에 남기지 않도록 본문으로 받고 일반 클래스로 둔다.
class InviteCodeRequest(
    @field:NotBlank
    @field:Size(max = MAX_RAW_CODE_LENGTH)
    val inviteCode: String,
) {
    fun toCommand(): InviteCodeCommand {
        return InviteCodeCommand.of(inviteCode)
    }

    fun toGroupCommand(
        groupId: String,
    ): GroupInvitationCommand {
        return GroupInvitationCommand.of(groupId, inviteCode)
    }

    companion object {
        private const val MAX_RAW_CODE_LENGTH = 255
    }
}
