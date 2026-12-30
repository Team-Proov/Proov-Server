package proov.domain.group.dto.command

import proov.domain.group.enums.GroupStatus

// 모임 목록의 조회 상태와 페이지 범위다. 커서에는 마지막 카드의 내 참여 ID만 사용한다.
class GetMyGroupsCommand private constructor(
    val status: GroupStatus,
    val cursor: String?,
    val size: Int,
) {
    companion object {
        fun of(
            status: GroupStatus,
            cursor: String?,
            size: Int,
        ): GetMyGroupsCommand {
            return GetMyGroupsCommand(status, cursor, size)
        }
    }
}
