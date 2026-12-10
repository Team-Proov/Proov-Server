package proov.domain.user.dto.response

data class MyPageResponse(
    val id: String,
    val nickname: String,
    val currentStreakDays: Int,
    val longestStreakDays: Int,
)
