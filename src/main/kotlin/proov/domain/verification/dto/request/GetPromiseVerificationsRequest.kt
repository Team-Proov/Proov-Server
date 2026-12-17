package proov.domain.verification.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import proov.domain.verification.dto.command.GetVerificationsCommand
import proov.global.common.pagination.CursorPage
import proov.global.common.pagination.TimeCursor

// 공약 하나의 인증 목록을 이어 읽을 위치와 한 번에 읽을 건수다.
data class GetVerificationsRequest(
    @field:Schema(description = "직전 응답에서 받은 커서. 첫 페이지는 보내지 않는다")
    val cursor: String? = null,

    @field:Min(1)
    @field:Max(CursorPage.MAX_SIZE.toLong())
    val size: Int = CursorPage.DEFAULT_SIZE,
) {
    fun toCommand(): GetVerificationsCommand {
        // 서버가 내려준 형식이 아닌 커서는 조회 조건으로 쓰지 않고 입력 오류로 응답한다.
        val timeCursor = cursor?.let { TimeCursor.parse(it) }

        return GetVerificationsCommand(timeCursor, size)
    }
}
