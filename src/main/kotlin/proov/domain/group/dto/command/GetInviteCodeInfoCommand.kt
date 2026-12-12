package proov.domain.group.dto.command

// 요청에서 검증하고 정규화한 초대 코드로 모임 정보를 조회한다.
class GetInviteCodeInfoCommand(
    val inviteCode: String,
)
