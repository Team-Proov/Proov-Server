package proov.domain.group.facade

import java.time.Clock
import java.time.temporal.ChronoUnit
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GetGroupVerificationsCommand
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
import proov.domain.group.dto.command.JoinGroupCommand
import proov.domain.group.dto.command.UpdateGroupCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupDetailResponse
import proov.domain.group.dto.response.GroupListResponse
import proov.domain.group.dto.response.GroupMemberExpelledResponse
import proov.domain.group.dto.response.GroupMemberRecordCountsResponse
import proov.domain.group.dto.response.GroupUpdatedResponse
import proov.domain.group.dto.response.GroupVerificationListResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.dto.response.InviteCodeResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.enums.GroupStatus
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.global.common.pagination.CursorPage
import proov.global.common.time.TimeZones
import proov.global.exception.ErrorCode
import proov.global.exception.CustomException

// 회원 정책 확인과 모임 처리를 연결한다. 회원 관련 조건이 늘어나도 모임 서비스가 회원 저장소를 직접 다루지 않는다.
@Component
class GroupFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val clock: Clock,
    private val promiseService: PromiseService,
) {
    // 하위 서비스는 기본 REQUIRED 전파로 이 트랜잭션에 참여하며 별도 트랜잭션을 열지 않는다.
    @Transactional
    fun createGroup(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        userService.getById(userId)

        return groupService.create(userId, command)
    }

    fun getInviteCodeInfo(
        userId: String,
        command: GetInviteCodeInfoCommand,
    ): InviteCodeInfoResponse {
        return groupService.getInviteCodeInfo(userId, command)
    }

    // 회원 확인부터 입장 판정과 참여 저장까지 한 트랜잭션으로 묶고, 모임 행 잠금도 이 경계가 끝날 때 해제한다.
    @Transactional
    fun joinGroup(
        userId: String,
        command: JoinGroupCommand,
    ): JoinedGroupResponse {
        userService.getById(userId)

        return groupService.join(userId, command)
    }

    @Transactional(readOnly = true)
    fun getMyGroups(
        userId: String,
        status: GroupStatus,
    ): GroupListResponse {
        userService.getById(userId)

        // 먼저 현재 참여한 모임을 고른다. 참여 모임이 없으면 공약 조회도 보내지 않는다.
        val groupSummaries = groupService.getJoinedGroupSummaries(userId, status)
        val promiseAchievements = groupService.getGroupPromiseAchievements(groupSummaries.map { it.groupId })

        return GroupListResponse.from(groupSummaries, promiseAchievements)
    }

    @Transactional(readOnly = true)
    fun getGroupDetail(
        userId: String,
        groupId: String,
    ): GroupDetailResponse {
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 없는 모임과 현재 참여하지 않은 모임은 여기서 거절한다. 멤버, 공약, 인증은 권한 확인 뒤 읽는다.
        val groupSummary = groupService.getJoinedGroupSummary(userId, groupId)
        val memberProfiles = groupService.getGroupMemberProfiles(groupId)
        val promiseAchievements = groupService.getGroupPromiseAchievements(listOf(groupId))

        // 요청 중 자정이 지나도 같은 하루를 조회한다. 다음 자정은 날짜로 구해 일광 절약 시간도 반영한다.
        val timeZone = user.timeZone ?: TimeZones.DEFAULT_USER_ZONE
        val today = requestedAt.atZone(timeZone).toLocalDate()
        val dayStartsAt = today.atStartOfDay(timeZone).toInstant()
        val nextDayStartsAt = today.plusDays(1).atStartOfDay(timeZone).toInstant()
        val verificationPage = groupService.getTodayVerificationPage(
            GetGroupVerificationsCommand(groupId, null, CursorPage.DEFAULT_SIZE),
            dayStartsAt,
            nextDayStartsAt,
        )

        return GroupDetailResponse.from(groupSummary, memberProfiles, promiseAchievements, verificationPage)
    }

    @Transactional(readOnly = true)
    fun getInviteCode(
        userId: String,
        groupId: String,
    ): InviteCodeResponse {
        userService.getById(userId)

        // 코드가 필요한 시점에 현재 참여와 종료 여부를 다시 확인한다. 상세 조회에서는 코드를 노출하지 않는다.
        return InviteCodeResponse.from(groupService.getInvitableGroup(userId, groupId))
    }

    @Transactional(readOnly = true)
    fun getTodayVerifications(
        userId: String,
        command: GetGroupVerificationsCommand,
    ): GroupVerificationListResponse {
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 참여 확인만 먼저 한다. 인증 페이지를 읽으려고 멤버 목록이나 전체 공약 정보를 불러오지 않는다.
        groupService.getJoinedGroup(userId, command.groupId)

        val timeZone = user.timeZone ?: TimeZones.DEFAULT_USER_ZONE
        val today = requestedAt.atZone(timeZone).toLocalDate()
        val dayStartsAt = today.atStartOfDay(timeZone).toInstant()
        val nextDayStartsAt = today.plusDays(1).atStartOfDay(timeZone).toInstant()
        val verificationPage = groupService.getTodayVerificationPage(command, dayStartsAt, nextDayStartsAt)

        return GroupVerificationListResponse.from(verificationPage)
    }

    // 모임 행 잠금부터 권한과 정원 확인, 저장까지 한 트랜잭션으로 묶는다. 입장이 같은 행에서 기다리므로 인원 판단이 어긋나지 않는다.
    @Transactional
    fun updateGroup(
        userId: String,
        command: UpdateGroupCommand,
    ): GroupUpdatedResponse {
        userService.getById(userId)

        return groupService.updateGroup(userId, command)
    }

    @Transactional
    fun endGroup(
        userId: String,
        groupId: String,
    ) {
        // 모임 잠금을 기다리는 사이 시간이 흘러도 종료 시각은 요청에 진입한 시각으로 남긴다.
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        groupService.endGroup(userId, groupId, requestedAt)
    }

    // 모임 한 행을 잠근 채 권한과 종료 여부를 확인하고 코드를 바꾼다. 같은 행에서 기다린 입장은 새 코드로 판정한다.
    @Transactional
    fun reissueInviteCode(
        userId: String,
        groupId: String,
    ): InviteCodeResponse {
        userService.getById(userId)
        val group = groupService.getOwnedGroupForUpdate(userId, groupId)

        // 종료된 모임은 새 멤버를 받지 않으므로 코드를 발급하지 않는다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }
        groupService.replaceInviteCode(group)

        return InviteCodeResponse.from(group)
    }

    // 권한 확인부터 코드 교체, 기록과 참여 삭제까지 한 트랜잭션으로 묶는다. 하나라도 실패하면 코드와 참여, 기록이 모두 그대로 남는다.
    @Transactional
    fun expelGroupMember(
        userId: String,
        groupId: String,
        groupMemberId: String,
    ): GroupMemberExpelledResponse {
        // 모임 잠금을 기다리는 사이 시간이 흘러도 기록을 숨긴 시각은 요청에 진입한 시각으로 남긴다.
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        // 모임 한 행을 잠그고 모임장인지 확인한다. 입장과 이 모임의 공약, 응원 쓰기가 같은 행에서 기다리고 커밋이나 롤백 시 풀린다.
        val group = groupService.getOwnedGroupForUpdate(userId, groupId)
        val expelledGroupMember = groupService.getGroupMemberToExpel(group, groupMemberId)

        // 내보낸 회원이 알고 있는 코드로 곧바로 돌아오지 못하게 초대 코드를 새로 발급한다.
        groupService.replaceInviteCode(group)

        // 공약 도메인의 기록을 먼저 숨긴 뒤 참여를 지운다. 새 코드로 다시 입장해도 새 참여라 이전 기록과 이어지지 않는다.
        promiseService.deleteGroupMemberRecords(expelledGroupMember, requestedAt)
        groupService.deleteGroupMember(expelledGroupMember)

        return GroupMemberExpelledResponse.from(group)
    }

    // 조회만 하므로 모임 행을 잠그지 않는다. 미리보기 뒤에 상태가 바뀌어도 실제 나가기가 잠금 아래에서 조건을 다시 판정한다.
    fun getGroupMemberRecordCounts(
        userId: String,
        groupId: String,
    ): GroupMemberRecordCountsResponse {
        userService.getById(userId)
        val leavingGroupMember = groupService.getGroupMemberToLeave(userId, groupId)

        return GroupMemberRecordCountsResponse.from(promiseService.countGroupMemberRecords(leavingGroupMember))
    }

    // 참여 확인부터 기록과 참여 삭제까지 한 트랜잭션으로 묶는다. 초대 코드는 바꾸지 않는다.
    @Transactional
    fun leaveGroup(
        userId: String,
        groupId: String,
    ) {
        // 모임 잠금을 기다리는 사이 시간이 흘러도 기록을 숨긴 시각은 요청에 진입한 시각으로 남긴다.
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        // 모임 한 행을 잠근 뒤 참여를 확인한다. 모임장의 내보내기나 종료와 겹쳐도 같은 행에서 차례를 기다리고 커밋이나 롤백 시 풀린다.
        groupService.getGroupForUpdate(groupId)
        val leavingGroupMember = groupService.getGroupMemberToLeave(userId, groupId)

        // 공약 도메인의 기록을 먼저 숨긴 뒤 참여를 지운다. 같은 코드로 다시 입장해도 새 참여라 이전 기록과 이어지지 않는다.
        promiseService.deleteGroupMemberRecords(leavingGroupMember, requestedAt)
        groupService.deleteGroupMember(leavingGroupMember)
    }
}
