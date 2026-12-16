package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Size
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.entity.User
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

data class UpdateProfileRequest(
    @field:Schema(description = "바꿀 닉네임. 생략하면 현재 닉네임을 유지")
    @field:Size(max = User.MAX_RAW_NICKNAME_LENGTH)
    val nickname: String? = null,

    @field:Schema(description = "기기 시간대의 IANA 지역 이름(예: Asia/Seoul). 생략하면 현재 시간대를 유지")
    val timeZone: String? = null,

    @field:Schema(description = "업로드 완료를 확인한 새 프로필 사진 ID. 생략하면 현재 사진을 유지")
    val photoId: String? = null,

    @field:Schema(description = "true면 현재 프로필 사진을 지우고 기본 이미지로 되돌림. photoId와 함께 보낼 수 없음")
    val resetPhoto: Boolean = false,
) {
    fun toCommand(): UpdateProfileCommand {
        // 사진을 바꾸면서 동시에 지울 수는 없다. 바꿀 항목이 하나도 없는 저장도 받지 않는다.
        val hasNoChange = nickname == null && timeZone == null && photoId == null && !resetPhoto
        if (hasNoChange || (photoId != null && resetPhoto)) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 닉네임을 보냈다면 가입과 같이 공백만 있는 값을 미입력으로 거절한다.
        if (nickname != null && nickname.isBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return UpdateProfileCommand.of(
            nickname,
            timeZone?.let { User.parseTimeZone(it) },
            photoId,
            resetPhoto,
        )
    }
}
