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

    @field:Schema(description = "공약마다 함께 읽을 인증 건수(1~20). 다음 인증은 nextRecordsCursor로 이어 조회")
    @field:Min(1)
    @field:Max(MAX_RECORD_SIZE.toLong())
    val recordSize: Int = MAX_RECORD_SIZE,
) {
    fun toCommand(): GetMyVerificationsCommand {
        // 서버가 내려준 형식이 아닌 커서는 조회 조건으로 쓰지 않고 입력 오류로 응답한다.
        val timeCursor = cursor?.let { TimeCursor.parse(it) }

        return GetMyVerificationsCommand(timeCursor, size, recordSize)
    }

    companion object {
        // 공약 묶음 한 페이지가 읽는 인증은 공약 수와 이 값의 곱이다. 한 응답이 지나치게 커지지 않게 공약별 건수는 작게 제한하고,
        // 더 읽을 인증은 nextRecordsCursor로 공약 인증 내역 조회 API에서 이어 읽는다.
        const val MAX_RECORD_SIZE = 20
    }
}
