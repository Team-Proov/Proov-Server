package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "모임 입장 거절 오류의 공통 부가 정보. 오류 코드와 문구는 기존 공통 응답을 사용")
class GroupJoinErrorData(
    @field:Schema(description = "입장 불가를 판정한 트랜잭션에서 읽은 현재 모임 정보. 결과 코드와 함께 카드와 안내 문구를 갱신하며 새 초대 코드는 포함하지 않음")
    val groupInfo: InviteCodeInfoResponse,
)
