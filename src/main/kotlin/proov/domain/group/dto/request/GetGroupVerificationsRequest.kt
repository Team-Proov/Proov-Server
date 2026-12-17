package proov.domain.group.dto.request

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.GetGroupVerificationsCommand
import proov.global.common.pagination.CursorPage

data class GetGroupVerificationsRequest(
    @field:Size(min = CursorPage.CURSOR_LENGTH, max = CursorPage.CURSOR_LENGTH)
    val cursor: String? = null,

    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val size: Int = CursorPage.DEFAULT_SIZE,
) {
    fun toCommand(
        groupId: String,
    ): GetGroupVerificationsCommand {
        return GetGroupVerificationsCommand(groupId, cursor, size)
    }
}
