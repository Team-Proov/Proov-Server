package proov.domain.group.dto

import proov.domain.group.dto.projection.InviteCodeInfoProjection
import proov.global.exception.ErrorCode

// 모임 입장 판정 결과다. GroupService.join이 반환하고 GroupFacade.joinGroup이 응답이나 오류로 바꾼다.
// 거절 응답에는 사진 도메인의 대표 이미지가 필요해, 서비스는 사유와 모임 카드 정보만 넘기고 응답 조립은 파사드가 한다.
sealed interface GroupJoinResult {
    // 참여를 저장했거나 이미 참여 중인 모임이다.
    data class Joined(
        val groupId: String,
    ) : GroupJoinResult

    // 종료, 코드 변경, 만석으로 입장하지 못했다. 판정할 때 잠근 모임에서 읽은 카드 정보를 함께 담는다.
    data class Rejected(
        val errorCode: ErrorCode,
        val inviteCodeInfo: InviteCodeInfoProjection,
    ) : GroupJoinResult
}
