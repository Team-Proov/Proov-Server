package proov.domain.group.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.entity.Group
import proov.global.common.validation.DisplayNamePolicy
import proov.global.common.validation.ValidDisplayName

data class CreateGroupRequest(
    // 요청 원문만 100자로 제한하고, 공백과 한글 조합을 정리한 이름의 내용은 기존 공통 검증을 사용한다.
    @field:Size(max = DisplayNamePolicy.MAX_RAW_LENGTH)
    @field:ValidDisplayName
    val name: String,

    @field:Schema(description = "모임장을 포함한 정원(1~10명). 생략하면 1명", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    @field:Min(Group.MIN_CAPACITY.toLong())
    @field:Max(Group.MAX_CAPACITY.toLong())
    val capacity: Int = Group.DEFAULT_CAPACITY,

    @field:Schema(description = "업로드를 마친 대표 이미지의 사진 ID. 생략하면 기본 이미지를 사용")
    val coverImageId: String? = null,
) {
    fun toCommand(): CreateGroupCommand {
        return CreateGroupCommand(name, capacity, coverImageId)
    }
}
