package proov.domain.group.dto.command

// 경로의 모임 ID와 요청에서 검증한 이름, 정원으로 모임 정보를 수정한다.
class UpdateGroupCommand private constructor(
    val groupId: String,
    val name: String,
    val capacity: Int,
) {
    companion object {
        fun of(
            groupId: String,
            name: String,
            capacity: Int,
        ): UpdateGroupCommand {
            return UpdateGroupCommand(groupId, name, capacity)
        }
    }
}
