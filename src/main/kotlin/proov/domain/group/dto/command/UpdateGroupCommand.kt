package proov.domain.group.dto.command

// 경로의 모임 ID와 요청에서 검증한 이름, 정원으로 모임 정보를 수정한다.
class UpdateGroupCommand private constructor(
    val groupId: String,
    val name: String,
    val capacity: Int,
    // 대표 이미지는 바꾸겠다고 요청한 경우에만 다루며, 그때 사진 ID가 없으면 기본 이미지로 되돌린다.
    val changesCoverPhoto: Boolean,
    val coverPhotoId: String?,
) {
    companion object {
        fun of(
            groupId: String,
            name: String,
            capacity: Int,
            changesCoverPhoto: Boolean,
            coverPhotoId: String?,
        ): UpdateGroupCommand {
            return UpdateGroupCommand(groupId, name, capacity, changesCoverPhoto, coverPhotoId)
        }
    }
}
