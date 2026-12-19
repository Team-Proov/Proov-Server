package proov.domain.group.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.UpdateGroupCommand
import proov.domain.group.entity.Group
import proov.global.common.validation.DisplayNamePolicy
import proov.global.common.validation.ValidDisplayName

data class UpdateGroupRequest(
    // 생성 요청과 같은 기준으로 원문만 100자로 제한하고, 정리한 이름의 내용은 공통 검증을 사용한다.
    @field:Size(max = DisplayNamePolicy.MAX_RAW_LENGTH)
    @field:ValidDisplayName
    val name: String,

    @field:Min(Group.MIN_CAPACITY.toLong())
    @field:Max(Group.MAX_CAPACITY.toLong())
    val capacity: Int,

    @field:Schema(description = "대표 이미지 변경. 생략하면 지금 이미지를 유지")
    val coverPhoto: GroupCoverPhotoRequest? = null,
) {
    fun toCommand(
        groupId: String,
    ): UpdateGroupCommand {
        // 변경 객체가 있으면 사진 ID가 비어 있어도 변경 요청이다. 그 경우 기본 이미지로 되돌린다.
        return UpdateGroupCommand.of(
            groupId,
            name,
            capacity,
            coverPhoto != null,
            coverPhoto?.photoId,
        )
    }
}
