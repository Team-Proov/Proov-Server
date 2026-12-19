package proov.domain.group.dto.request

import io.swagger.v3.oas.annotations.media.Schema

// 모임 정보 수정에서 대표 이미지를 바꿀 때만 보낸다. 이 객체를 생략하면 지금 이미지를 유지한다.
data class GroupCoverPhotoRequest(
    @field:Schema(description = "업로드를 마친 사진 ID. null이면 기본 이미지로 되돌림")
    val photoId: String?,
)
