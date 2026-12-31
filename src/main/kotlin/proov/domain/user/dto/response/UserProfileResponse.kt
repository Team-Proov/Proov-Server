package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import proov.domain.user.entity.User

// 내 기본 정보 조회와 프로필 수정에서 공통으로 반환하는 회원 정보다.
class UserProfileResponse private constructor(
    val id: String,
    val nickname: String,

    @field:Schema(description = "가입 당시 회원 시간대 기준 날짜. 이후 시간대를 변경해도 유지", example = "2027-01-01")
    val signedUpOn: LocalDate,
) {
    companion object {
        // 조회와 수정 모두 회원에 저장된 가입일을 그대로 반환한다.
        fun from(
            user: User,
        ): UserProfileResponse {
            return UserProfileResponse(user.id, user.nickname, user.signedUpOn)
        }
    }
}
