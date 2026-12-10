package proov.global.common.response

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

class ApiResponse<T> private constructor(
    val status: Int,
    val code: String,
    val message: String,
    val data: T?,
) {
    companion object {
        fun <T> ok(
            data: T,
        ): ResponseEntity<ApiResponse<T>> {
            return of(HttpStatus.OK, "요청에 성공했습니다.", data)
        }

        fun ok(): ResponseEntity<ApiResponse<Unit>> {
            return of(HttpStatus.OK, "요청에 성공했습니다.", null)
        }

        fun <T> created(
            data: T,
        ): ResponseEntity<ApiResponse<T>> {
            return of(HttpStatus.CREATED, "생성되었습니다.", data)
        }

        private fun <T> of(
            status: HttpStatus,
            message: String,
            data: T?,
        ): ResponseEntity<ApiResponse<T>> {
            return ResponseEntity.status(status).body(
                ApiResponse(
                    status.value(),
                    status.name,
                    message,
                    data,
                ),
            )
        }
    }
}
