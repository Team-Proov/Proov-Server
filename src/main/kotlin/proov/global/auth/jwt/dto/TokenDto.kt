package proov.global.auth.jwt.dto

import java.time.Instant

// 토큰 종류와 무관하게 원문과 만료 시각을 전달한다. HTTP 응답 필드명은 각 Response DTO가 결정한다.
// 자동 toString에 토큰이 노출되지 않도록 data class를 사용하지 않는다.
class TokenDto private constructor(
    val value: String,

    val expiresAt: Instant,
) {
    companion object {
        fun of(
            value: String,
            expiresAt: Instant,
        ): TokenDto {
            return TokenDto(value, expiresAt)
        }
    }
}
