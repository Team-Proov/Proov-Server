package proov.domain.verification.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.global.common.pagination.CursorPage
import proov.global.common.pagination.TimeCursor

data class GetMyVerificationsRequest(
    val cursor: String? = null,

    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val size: Int = CursorPage.DEFAULT_SIZE,

    @field:Schema(description = "공약마다 함께 읽을 인증 건수. 다음 인증은 nextRecordsCursor로 이어 조회")
    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val recordSize: Int = CursorPage.DEFAULT_SIZE,
) {
    fun toCommand(): GetMyVerificationsCommand {
        return GetMyVerificationsCommand(cursor?.let(TimeCursor::parse), size, recordSize)
    }
}
