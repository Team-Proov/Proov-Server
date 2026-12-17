package proov.domain.verification.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.global.common.pagination.CursorPage

// 나의 인증 기록 조회 API의 쿼리 파라미터다.
data class GetMyVerificationsRequest(
    @field:Schema(description = "직전 응답의 nextCursor. 첫 페이지는 보내지 않는다")
    @field:Size(min = CursorPage.CURSOR_LENGTH, max = CursorPage.CURSOR_LENGTH)
    val cursor: String? = null,

    @field:Schema(description = "한 번에 읽을 공약 수(1~100, 기본 20)")
    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val size: Int = CursorPage.DEFAULT_SIZE,

    @field:Schema(description = "공약마다 함께 읽을 인증 수(1~20, 기본 20). 다음 인증은 nextRecordsCursor로 이어 조회")
    @field:Min(1)
    @field:Max(MAX_RECORD_SIZE.toLong())
    val recordSize: Int = MAX_RECORD_SIZE,
) {
    fun toCommand(): GetMyVerificationsCommand {
        return GetMyVerificationsCommand(cursor, size, recordSize)
    }

    companion object {
        // 공약 묶음 한 페이지가 읽는 인증은 공약 수와 이 값의 곱이다. 한 응답이 지나치게 커지지 않게 공약별 건수는 작게 제한하고,
        // 더 읽을 인증은 nextRecordsCursor로 공약 인증 내역 조회 API에서 이어 읽는다.
        const val MAX_RECORD_SIZE = 20
    }
}
