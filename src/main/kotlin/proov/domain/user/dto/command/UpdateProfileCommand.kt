package proov.domain.user.dto.command

import java.time.ZoneId

// 이번 저장에서 바꿀 프로필 항목만 담는다. null인 항목은 현재 값을 유지한다.
// 닉네임의 공백 정리와 글자 검증은 회원 엔티티가 가입과 같은 규칙으로 처리한다.
class UpdateProfileCommand private constructor(
    val nickname: String?,
    val timeZone: ZoneId?,
    val photoId: String?,
    val resetPhoto: Boolean,
) {
    companion object {
        fun of(
            nickname: String?,
            timeZone: ZoneId?,
            photoId: String?,
            resetPhoto: Boolean,
        ): UpdateProfileCommand {
            return UpdateProfileCommand(nickname, timeZone, photoId, resetPhoto)
        }
    }
}
