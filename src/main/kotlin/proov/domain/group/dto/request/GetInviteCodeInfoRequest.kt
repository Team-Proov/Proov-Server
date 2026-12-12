package proov.domain.group.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
import proov.domain.group.policy.InviteCodePolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 코드 입력 완료 시 이름과 인원 등 입장 전 모임 정보를 한 번에 조회한다.
class GetInviteCodeInfoRequest(
    @field:NotBlank
    @field:Size(max = InviteCodePolicy.MAX_INPUT_LENGTH)
    val inviteCode: String,
) {
    fun toCommand(): GetInviteCodeInfoCommand {
        val normalizedCode = InviteCodePolicy.normalizeInput(inviteCode)
            ?: throw CustomException(ErrorCode.INVALID_INPUT)

        return GetInviteCodeInfoCommand(normalizedCode)
    }
}
