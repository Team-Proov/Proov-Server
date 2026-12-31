package proov.domain.group.service

import java.time.Instant
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.GroupPromiseAchievementResult
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GetGroupVerificationsCommand
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
import proov.domain.group.dto.command.GetMyGroupsCommand
import proov.domain.group.dto.command.JoinGroupCommand
import proov.domain.group.dto.projection.GroupMemberProfileProjection
import proov.domain.group.dto.projection.GroupPromiseProjection
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.domain.group.dto.projection.JoinedGroupCountsProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupJoinRejectedResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.enums.GroupStatus
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.global.common.pagination.CursorPage
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.LocalDate

@Service
class GroupService(
    private val groupRepository: GroupRepository,
    private val inviteCodeService: InviteCodeService,
    private val groupMemberRepository: GroupMemberRepository,
) {
    @Transactional
    fun create(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        // 기본 REQUIRED 전파로 파사드 트랜잭션에 참여해 모임, 모임장 참여와 코드 이력을 함께 저장한다.
        val inviteCode = inviteCodeService.issueUniqueCode()
        val group = groupRepository.save(
            Group.create(command.name, inviteCode, command.capacity),
        )
        groupMemberRepository.save(
            GroupMember.create(group.id, userId, GroupMemberRole.OWNER),
        )

        return GroupCreatedResponse.from(group)
    }

    @Transactional
    fun join(
        userId: String,
        command: JoinGroupCommand,
    ): JoinedGroupResponse {
        // 입장 버튼을 눌렀을 때만 참여를 저장하며, 이전 조회 결과가 아닌 현재 상태를 다시 확인한다.
        // 해당 모임 1행에만 쓰기 잠금을 잡는다. 다른 입장과 정원 변경, 코드 교체, 종료가 같은 행에서 차례를 기다린다.
        // 현재 상태 확인부터 참여 저장까지 잠금을 유지하고 커밋이나 롤백 시 해제한다.
        // 코드로 다시 모임을 찾지 않고 최초 확인한 ID를 사용해야 코드 변경과 모임 종료를 구분할 수 있다.
        val group = groupRepository.findLockedById(command.groupId)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 입장 성공 뒤 응답을 놓친 재요청은 기존 모임 ID를 반환한다. 코드 변경, 만석, 종료 뒤에도 중복 저장하지 않는다.
        if (groupMemberRepository.existsByGroupIdAndUserId(group.id, userId)) {
            return JoinedGroupResponse(group.id)
        }

        val inviteCodeInfo = groupRepository.findInviteCodeInfoById(group.id, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 입장 불가 사유는 종료, 코드 변경, 만석 순서로 판단한다. 여러 조건이 겹치면 앞의 안내를 우선한다.
        val joinErrorCode = when {
            group.endedAt != null -> ErrorCode.GROUP_ENDED
            group.inviteCode != command.inviteCode -> ErrorCode.INVITE_CODE_CHANGED
            inviteCodeInfo.memberCount >= group.capacity -> ErrorCode.GROUP_CAPACITY_REACHED
            else -> null
        }

        // 입장 거절 세 경우 모두 기존 공통 예외 처리에 같은 카드 정보를 전달한다. 새 초대 코드는 공개하지 않는다.
        if (joinErrorCode != null) {
            throw CustomException(joinErrorCode, data = GroupJoinRejectedResponse(InviteCodeInfoResponse.from(inviteCodeInfo)))
        }

        groupMemberRepository.save(
            GroupMember.create(group.id, userId),
        )

        return JoinedGroupResponse(group.id)
    }

    @Transactional
    fun getGroupForUpdate(
        groupId: String,
    ): Group {
        // 모임 한 행을 잠근다. 파사드의 같은 트랜잭션에 참여하고 작업이 끝나면 잠금이 풀린다.
        return groupRepository.findLockedById(groupId) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
    }

    @Transactional
    fun getOngoingGroupForShare(
        groupId: String,
    ): Group {
        val group = groupRepository.findSharedById(groupId) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }

        return group
    }

    @Transactional
    fun getOngoingGroupForUpdate(
        groupId: String,
    ): Group {
        val group = getGroupForUpdate(groupId)

        // 생성과 수정은 진행 중 모임에서만 허용한다. 종료 여부와 무관한 삭제용 조회와 구분한다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }

        return group
    }

    @Transactional
    fun replaceInviteCode(
        group: Group,
    ) {
        // 호출자가 잠근 모임의 코드를 새로 발급한 코드로 바꾼다. 이전 코드는 발급 이력에 남아 어느 모임에도 다시 발급되지 않는다.
        group.replaceInviteCode(inviteCodeService.issueUniqueCode())
    }

    @Transactional
    fun deleteGroupMember(
        groupMember: GroupMember,
    ) {
        // JPA 삭제를 호출하면 엔티티의 @SQLDelete가 소프트 삭제로 처리한다. 같은 회원이 다시 입장하면 새 참여 행이 생긴다.
        groupMemberRepository.delete(groupMember)
    }

    // TODO(#6) 모임장 계정 탈퇴 시 진행 중인 모임을 종료할지, 남은 멤버에게 승계할지 기획 확인이 필요하다.
    // 모임장 혼자라면 모임과 기록을 어떻게 처리할지, 한 명이 남으면 자동 승계할지, 여러 명이면 무작위로 정할지 확인한다.
    // 현재는 승계 없이 모임을 종료하고 다른 멤버와 기록은 보존한다.
    @Transactional
    fun endOwnedGroupsAndGetMembershipsForWithdrawal(
        userId: String,
        withdrawnAt: Instant,
    ): List<GroupMember> {
        // 모임 생성과 입장도 회원부터 잠그므로 이 회원의 참여가 뒤늦게 추가되지 않는다.
        val groups = groupRepository.findJoinedGroupsForUpdate(userId)
        if (groups.isEmpty()) {
            return emptyList()
        }

        // 잠금을 기다리는 동안 나가거나 내보내진 참여는 제외한다. 이미 종료한 모임은 최초 종료 시각을 유지한다.
        val memberships = groupMemberRepository.findAllByUserId(userId)
        val membershipsByGroupId = memberships.associateBy { it.groupId }
        val ownedGroupIds = groups.filter { it.endedAt == null && membershipsByGroupId[it.id]?.role == GroupMemberRole.OWNER }
            .map { it.id }
        if (ownedGroupIds.isNotEmpty()) {
            groupRepository.endOwnedGroupsOnWithdrawal(ownedGroupIds, withdrawnAt)
        }

        return memberships
    }

    // 탈퇴 트랜잭션에서 모임별 기록을 숨긴 뒤 호출한다. 일반 나가기처럼 초대 코드는 바꾸지 않는다.
    @Transactional
    fun deleteMembershipsOnWithdrawal(
        userId: String,
        withdrawnAt: Instant,
    ) {
        groupMemberRepository.deleteMembershipsOnWithdrawal(userId, withdrawnAt)
    }

    @Transactional
    fun endGroup(
        userId: String,
        groupId: String,
        endedAt: Instant,
    ) {
        // 모임 행을 잠그고 모임장인지 확인한다. 모임장이 아니면 403, 모임 밖 회원이면 404로 거절한다.
        // 이미 종료된 모임의 재요청도 성공으로 응답하므로 진행 여부는 확인하지 않는다.
        val group = getOwnedGroupForUpdate(userId, groupId)

        // 최초 종료 시각은 엔티티가 지킨다. 참여와 공약, 인증은 종료 후 기록 조회에 쓰이므로 그대로 둔다.
        group.markAsEnded(endedAt)
    }

    @Transactional
    fun getOwnedGroupForUpdate(
        userId: String,
        groupId: String,
    ): Group {
        // 모임 한 행을 잠근 뒤 역할을 확인한다. 종료와 내보내기가 입장과 같은 행에서 차례를 기다린다.
        val group = getGroupForUpdate(groupId)

        // 모임 밖 회원에게는 없는 모임과 같은 응답을 주어 모임의 존재를 드러내지 않는다.
        val groupMember = groupMemberRepository.findByGroupIdAndUserId(group.id, userId)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 모임장은 처음 만든 회원으로 고정이다. 초대받아 들어온 참여자는 모임을 관리할 수 없다.
        if (groupMember.role != GroupMemberRole.OWNER) {
            throw CustomException(ErrorCode.GROUP_OWNER_ONLY)
        }

        return group
    }

    fun getInviteCodeInfo(
        userId: String,
        command: GetInviteCodeInfoCommand,
    ): InviteCodeInfoResponse {
        // 코드로 모임 정보와 인원, 내 참여 여부를 읽는다. 실제 입장 시에는 상태를 다시 검사한다.
        val inviteCodeInfo = groupRepository.findInviteCodeInfoByCode(command.inviteCode, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.INVITE_CODE_NOT_FOUND)

        // 종료된 모임은 신규 입장 화면으로 안내하지 않는다.
        if (inviteCodeInfo.targetGroup.endedAt != null) {
            throw CustomException(ErrorCode.INVITE_CODE_NOT_FOUND)
        }

        return InviteCodeInfoResponse.from(inviteCodeInfo)
    }

    fun getGroupMemberId(
        userId: String,
        groupId: String,
    ): String {
        // 회원 ID가 아닌 이 모임에 참여한 GroupMember의 ID를 반환한다.
        return groupMemberRepository.findByGroupIdAndUserId(groupId, userId)?.id
            ?: throw CustomException(ErrorCode.FORBIDDEN)
    }

    // 모임을 만들거나 들어간 적이 한 번이라도 있는지 확인한다. 나간 모임, 내보내진 모임, 종료된 모임도 포함한다.
    fun hasEverJoinedGroup(
        userId: String,
    ): Boolean {
        return groupMemberRepository.existsIncludingDeletedByUserId(userId)
    }

    fun isGroupMember(
        userId: String,
        groupId: String,
    ): Boolean {
        return groupMemberRepository.existsByGroupIdAndUserId(groupId, userId)
    }

    // 응원은 지금 참여 중인 회원이 친구에게만 보낸다. 조회 권한 확인과 잠금 사이에 나갔을 수 있어 잠근 뒤 확인한다.
    fun validateCheer(
        senderUserId: String,
        groupId: String,
        receiverGroupMemberId: String,
    ) {
        if (!isGroupMember(senderUserId, groupId)) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }
        if (getGroupMemberById(receiverGroupMemberId).userId == senderUserId) {
            throw CustomException(ErrorCode.CHEER_TO_SELF_NOT_ALLOWED)
        }
    }

    // 마지막 모임 뒤가 더 있는지 알 수 있게 한 건을 더 읽는다.
    fun getJoinedGroupSummaries(
        userId: String,
        command: GetMyGroupsCommand,
    ): CursorPage<JoinedGroupSummaryProjection> {
        val groupSummaries = groupRepository.findJoinedGroupSummaries(
            userId,
            command.status,
            command.cursor,
            limit = command.size + 1,
        )

        return CursorPage.of(groupSummaries, command.size) { it.myGroupMemberId }
    }

    fun countJoinedGroups(
        userId: String,
    ): JoinedGroupCountsProjection {
        return groupRepository.countJoinedGroups(userId)
    }

    fun getJoinedGroupSummary(
        userId: String,
        groupId: String,
    ): JoinedGroupSummaryProjection {
        return groupRepository.findJoinedGroupSummary(userId, groupId) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
    }

    // 회원이 현재 참여 중인 모임을 읽는다. 참여하지 않은 모임과 없는 모임은 같은 404로 응답한다.
    fun getJoinedGroup(
        userId: String,
        groupId: String,
    ): Group {
        return groupRepository.findJoinedGroup(userId, groupId) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
    }

    fun getInvitableGroup(
        userId: String,
        groupId: String,
    ): Group {
        val group = getJoinedGroup(userId, groupId)

        // 현재 참여자라도 종료된 모임으로 새 멤버를 초대할 수 없다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }

        return group
    }

    fun getGroupMemberProfiles(
        groupId: String,
    ): List<GroupMemberProfileProjection> {
        return groupRepository.findGroupMemberProfiles(groupId)
    }

    fun getGroupPromiseAchievements(
        groupIds: List<String>,
    ): List<GroupPromiseAchievementResult> {
        // 빈 IN 조회를 보내지 않는다. 모임 목록이 비어 있으면 회원과 모임 조회 두 번으로 끝난다.
        if (groupIds.isEmpty()) {
            return emptyList()
        }

        val groupPromises = groupRepository.findGroupPromises(groupIds)

        return getPromiseAchievements(groupPromises)
    }

    fun getFriendPromiseAchievements(
        group: Group,
        viewerUserId: String,
        cheerDate: LocalDate,
    ): List<GroupPromiseAchievementResult> {
        val friendPromises = groupRepository.findFriendPromises(group.id, viewerUserId, cheerDate)

        return getPromiseAchievementsInGroup(group, friendPromises)
    }

    fun getMyPromiseAchievements(
        group: Group,
        viewerUserId: String,
    ): List<GroupPromiseAchievementResult> {
        val myPromises = groupRepository.findMyPromises(group.id, viewerUserId)

        return getPromiseAchievementsInGroup(group, myPromises)
    }

    fun getTodayVerificationPage(
        command: GetGroupVerificationsCommand,
        dayStartsAt: Instant,
        nextDayStartsAt: Instant,
    ): CursorPage<GroupVerificationRecordProjection> {
        // 한 건 더 읽어 다음 페이지를 판단한다. 전체 인증 건수 조회는 하지 않는다.
        val verificationRecords = groupRepository.findGroupVerifications(
            command.groupId,
            dayStartsAt,
            nextDayStartsAt,
            command.cursor,
            command.size + 1,
        )

        return CursorPage.of(verificationRecords, command.size) { it.verificationId }
    }

    fun getGroupMemberToExpel(
        group: Group,
        groupMemberId: String,
    ): GroupMember {
        // 종료된 모임은 기록만 볼 수 있어 참여자를 내보내지 않는다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }

        // 다른 모임의 참여 ID나 이미 나간 참여는 이 모임의 현재 참여자가 아니다.
        val groupMember = groupMemberRepository.findByIdAndGroupId(groupMemberId, group.id)
            ?: throw CustomException(ErrorCode.GROUP_MEMBER_NOT_FOUND)

        // 모임장은 승계 없이 고정이라 자신을 내보낼 수 없다. 모임을 그만하려면 종료해야 한다.
        if (groupMember.role == GroupMemberRole.OWNER) {
            throw CustomException(ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
        }

        return groupMember
    }

    // 모임에서 나갈 수 있는 참여를 찾는다. 나가기 미리보기가 실제 나가기와 같은 조건으로 거절하도록 여기 한 곳에서 판정한다.
    fun getGroupMemberToLeave(
        group: Group,
        userId: String,
    ): GroupMember {
        // 모임 밖 회원에게는 없는 모임과 같은 응답을 주어 모임의 존재를 드러내지 않는다.
        val groupMember = groupMemberRepository.findByGroupIdAndUserId(group.id, userId)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 모임장은 승계 없이 고정이라 나갈 수 없다. 모임을 그만하려면 종료해야 한다.
        if (groupMember.role == GroupMemberRole.OWNER) {
            throw CustomException(ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
        }

        // 종료된 모임은 기록만 볼 수 있어 참여를 바꾸지 않는다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }

        return groupMember
    }

    fun getGroupMemberById(
        groupMemberId: String,
    ): GroupMember {
        return groupMemberRepository.findById(groupMemberId).orElseThrow { CustomException(ErrorCode.GROUP_MEMBER_NOT_FOUND) }
    }

    // 종료된 모임은 공약 카드에 달성률이 없으므로 인증을 조회하지 않는다.
    private fun getPromiseAchievementsInGroup(
        group: Group,
        promises: List<GroupPromiseProjection>,
    ): List<GroupPromiseAchievementResult> {
        if (group.endedAt != null) {
            return promises.map(GroupPromiseAchievementResult::ofEndedGroup)
        }

        return getPromiseAchievements(promises)
    }

    // 공약들의 인증을 날짜별로 한 번에 세어 달성률을 붙인다. 공약이 없으면 조회를 보내지 않는다.
    private fun getPromiseAchievements(
        promises: List<GroupPromiseProjection>,
    ): List<GroupPromiseAchievementResult> {
        if (promises.isEmpty()) {
            return emptyList()
        }

        val promiseIds = promises.map { it.promiseId }
        val dailyCountsByPromiseId = groupRepository.countDailyVerifications(promiseIds).groupBy { it.promiseId }

        // 인증이 없는 공약은 집계 결과에 없으므로 빈 목록으로 계산해 달성률 0으로 남긴다.
        return promises.map { promise ->
            GroupPromiseAchievementResult.of(promise, dailyCountsByPromiseId[promise.promiseId].orEmpty())
        }
    }
}
