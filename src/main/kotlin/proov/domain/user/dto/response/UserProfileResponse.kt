package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import proov.domain.user.entity.User

// 내 기본 정보 조회와 프로필 수정에서 공통으로 반환하는 회원 정보다.
class UserProfileResponse private constructor(
    val id: String,
    val nickname: String,

    @field:Schema(description = "현재 계정의 생성 시각(UTC). 가입일은 회원 시간대로 변환한 날짜", example = "2026-12-31T15:30:00Z")
    val createdAt: Instant,
) {
    companion object {
        // 닉네임을 변경해도 가입 시점은 회원을 처음 저장한 시각으로 유지한다.
        fun from(
            user: User,
        ): UserProfileResponse {
            return UserProfileResponse(user.id, user.nickname, user.createdAt)
        }
    }
}
