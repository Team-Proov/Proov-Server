package proov.domain.group.dto.command

import proov.domain.group.policy.GroupInviteCodePolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.util.Locale

class InviteCodeCommand private constructor(
    val inviteCode: String,
) {
    companion object {
        private val CODE_FORMAT = Regex(GroupInviteCodePolicy.PATTERN)

        fun of(
            inviteCode: String,
        ): InviteCodeCommand {
            val normalizedInviteCode = inviteCode.trim().uppercase(Locale.ROOT)
            if (!CODE_FORMAT.matches(normalizedInviteCode)) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return InviteCodeCommand(normalizedInviteCode)
        }
    }
}
