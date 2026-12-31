package proov.domain.group.dto.projection

import proov.domain.group.entity.Group

// 초대 코드로 확인한 모임과 현재 인원, 모임장 닉네임, 요청한 회원의 참여 여부다.
// GroupRepository의 JPQL이 별칭으로 채우고, 초대 코드 조회 응답과 입장 거절 응답을 만들 때 쓴다.
interface InviteCodeInfoProjection {
    val targetGroup: Group
    val ownerNickname: String?
    val memberCount: Long
    val joined: Boolean
}
