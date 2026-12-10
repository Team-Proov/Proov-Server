package proov.domain.group.model

import java.util.UUID

// 수정 요청에서 변경 자체를 생략할 수 있다. 변경을 요청하면서 photoId를 비우면 기본 이미지로 복원한다.
data class GroupCoverPhotoChange(val photoId: UUID?)
