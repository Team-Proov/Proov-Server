package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.entity.Group

@Schema(description = "생성 완료 화면에 표시할 모임 이름과 초대 코드")
class GroupCreatedResponse private constructor(
    @field:Schema(
        description = "생성한 모임 ID. 모임 이동과 첫 공약 등록 대상 선택에 사용",
        example = "0KZ8Q3V7R2M4T",
    )
    val groupId: String,

    @field:Schema(
        description = "공백 등을 정리해 실제 저장한 모임 이름",
        example = "매일 한 걸음",
    )
    val groupName: String,

    @field:Schema(
        description = "생성 완료 화면에서 표시하고 복사하거나 공유할 영문 대문자와 숫자 8자리 초대 코드",
        example = "K7QX2M9P",
    )
    val inviteCode: String,
) {
    companion object {
        fun from(
            group: Group,
        ): GroupCreatedResponse {
            return GroupCreatedResponse(
                groupId = group.id,
                groupName = group.name,
                inviteCode = group.inviteCode,
            )
        }
    }
}
