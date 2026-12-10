package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Size
import proov.domain.user.entity.User
import java.util.UUID

data class UpdateProfileRequest(
    @field:Size(max = User.MAX_RAW_NICKNAME_LENGTH)
    val nickname: String? = null,

    @field:Schema(description = "로그인한 회원이 업로드한 교체 사진 ID")
    val photoId: UUID? = null,

    @field:Schema(description = "true면 현재 사진을 지우고 앱의 기본 이미지를 사용합니다.")
    val resetPhoto: Boolean = false,
)
