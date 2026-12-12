package proov.domain.group.dto.command

import io.hypersistence.tsid.TSID
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 코드 확인으로 식별한 모임과 입력 코드를 함께 묶어, 코드 변경 후 다른 모임에 입장하는 일을 막는다.
class GroupInvitationCommand private constructor(
    val groupId: String,
    val inviteCode: String,
) {
    companion object {
        fun of(
            groupId: String,
            inviteCode: String,
        ): GroupInvitationCommand {
            // 경로의 모임 ID가 잘못된 요청은 DB 조회 전에 입력 오류로 돌려준다.
            if (!TSID.isValid(groupId)) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            val code = InviteCodeCommand.of(inviteCode)

            return GroupInvitationCommand(groupId, code.inviteCode)
        }
    }
}
