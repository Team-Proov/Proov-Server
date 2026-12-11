package proov.domain.group.dto.command

import proov.domain.group.policy.GroupInviteCodePolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.util.Locale
import java.util.regex.Pattern

// 미리보기와 가입이 같은 코드로 조회하도록 입력 형식을 확인하고 대문자로 정규화한다.
class InviteCodeCommand private constructor(
    val inviteCode: String,
) {
    companion object {
        // 영문 소문자 입력은 허용하되 대문자 변환으로 다른 문자가 실제 코드와 같아지는 것을 막는다.
        private val INPUT_FORMAT = Pattern.compile(GroupInviteCodePolicy.PATTERN, Pattern.CASE_INSENSITIVE)

        fun of(
            inviteCode: String,
        ): InviteCodeCommand {
            val trimmedCode = inviteCode.trim()
            if (!INPUT_FORMAT.matcher(trimmedCode).matches()) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return InviteCodeCommand(trimmedCode.uppercase(Locale.ROOT))
        }
    }
}
