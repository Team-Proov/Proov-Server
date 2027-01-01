package proov.domain.group.dto.request

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.GetMyGroupsCommand
import proov.domain.group.enums.GroupStatus
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.pagination.CursorPage
import proov.global.common.validation.ValidEnum

// 모임 탭을 바꾸면 이전 탭의 커서를 보내지 않고 첫 페이지부터 조회한다.
data class GetMyGroupsRequest(
    @field:ValidEnum(GroupStatus::class)
    val status: String = GroupStatus.ONGOING.name,

    @field:Size(min = CursorPage.CURSOR_LENGTH, max = CursorPage.CURSOR_LENGTH)
    val cursor: String? = null,

    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val size: Int = CursorPage.DEFAULT_SIZE,
) {
    fun toCommand(): GetMyGroupsCommand {
        return GetMyGroupsCommand.of(
            ofIgnoreCase<GroupStatus>(status),
            cursor,
            size,
        )
    }
}
