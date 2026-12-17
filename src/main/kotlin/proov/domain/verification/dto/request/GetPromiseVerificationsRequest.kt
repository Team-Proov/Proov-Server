package proov.domain.verification.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.verification.dto.command.GetPromiseVerificationsCommand
import proov.global.common.pagination.CursorPage

// 공약 인증 내역 조회 API의 쿼리 파라미터다.
data class GetPromiseVerificationsRequest(
    @field:Schema(description = "직전 응답의 nextCursor 또는 나의 인증 기록의 nextRecordsCursor. 첫 페이지는 보내지 않는다")
    @field:Size(min = CursorPage.CURSOR_LENGTH, max = CursorPage.CURSOR_LENGTH)
    val cursor: String? = null,

    @field:Schema(description = "한 번에 읽을 인증 수(1~100, 기본 20)")
    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val size: Int = CursorPage.DEFAULT_SIZE,
) {
    fun toCommand(
        promiseId: String,
    ): GetPromiseVerificationsCommand {
        return GetPromiseVerificationsCommand(promiseId, cursor, size)
    }
}
