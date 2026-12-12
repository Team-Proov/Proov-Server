package proov.domain.group.dto.command

// 처음 확인한 모임 ID와 코드로 입장 조건을 다시 검사하고 참여를 저장한다.
class JoinGroupCommand(
    val groupId: String,
    val inviteCode: String,
)
