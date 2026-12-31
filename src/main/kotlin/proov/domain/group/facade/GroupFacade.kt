package proov.domain.group.facade

import proov.domain.promise.service.PromiseService
import proov.domain.group.dto.response.GroupLeavePreviewResponse
import java.time.Clock
import java.time.temporal.ChronoUnit
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.GroupJoinResult
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GetGroupVerificationsCommand
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
import proov.domain.group.dto.command.GetMyGroupsCommand
import proov.domain.group.dto.command.JoinGroupCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupDetailResponse
import proov.domain.group.dto.response.GroupJoinRejectedResponse
import proov.domain.group.dto.response.GroupListResponse
import proov.domain.group.dto.response.GroupVerificationListResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.dto.response.InviteCodeResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.enums.GroupStatus
import proov.domain.group.service.GroupService
import proov.domain.s3.enums.ImageTargetType
import proov.domain.s3.service.S3Service
import proov.domain.user.service.UserService
import proov.global.common.time.TimeZones
import proov.global.exception.ErrorCode
import proov.global.exception.CustomException

// 회원 정책 확인과 모임 처리를 연결한다. 회원 관련 조건이 늘어나도 모임 서비스가 회원 저장소를 직접 다루지 않는다.
@Component
class GroupFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val clock: Clock,
    private val s3Service: S3Service,
) {
    // 하위 서비스는 기본 REQUIRED 전파로 이 트랜잭션에 참여하며 별도 트랜잭션을 열지 않는다.
    @Transactional
    fun createGroup(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        userService.getById(userId)

        val createdGroup = groupService.create(userId, command)

        // 대표 이미지를 고른 경우 모임 저장과 같은 트랜잭션에서 연결한다. 쓸 수 없는 사진이면 모임과 참여, 코드 이력도 함께 롤백된다.
        if (command.coverImageId != null) {
            s3Service.attachImage(userId, command.coverImageId, ImageTargetType.GROUP_COVER, createdGroup.groupId)
        }

        return createdGroup
    }

    fun getInviteCodeInfo(
        userId: String,
        command: GetInviteCodeInfoCommand,
    ): InviteCodeInfoResponse {
        val inviteCodeInfo = groupService.getInviteCodeInfo(userId, command)
        val coverImage = s3Service.getImageByTarget(ImageTargetType.GROUP_COVER, inviteCodeInfo.targetGroup.id)

        return InviteCodeInfoResponse.from(inviteCodeInfo, coverImage)
    }

    // 회원 확인부터 입장 판정과 참여 저장까지 한 트랜잭션으로 묶고, 모임 행 잠금도 이 경계가 끝날 때 해제한다.
    @Transactional
    fun joinGroup(
        userId: String,
        command: JoinGroupCommand,
    ): JoinedGroupResponse {
        userService.getById(userId)

        // 거절이면 판정 때 읽은 모임 카드에 대표 이미지를 붙여 오류 응답의 data로 내려준다. 앱은 이 값으로 카드를 갱신한다.
        return when (val joinResult = groupService.join(userId, command)) {
            is GroupJoinResult.Joined -> JoinedGroupResponse(joinResult.groupId)
            is GroupJoinResult.Rejected -> {
                val inviteCodeInfo = joinResult.inviteCodeInfo
                val coverImage = s3Service.getImageByTarget(ImageTargetType.GROUP_COVER, inviteCodeInfo.targetGroup.id)
                val groupInfo = InviteCodeInfoResponse.from(inviteCodeInfo, coverImage)

                throw CustomException(
                    joinResult.errorCode,
                    data = GroupJoinRejectedResponse(groupInfo),
                )
            }
        }
    }

    // 모임 목록의 한 페이지를 조회하고, 화면에 표시할 진행 중 모임만 달성률을 계산한다.
    @Transactional(readOnly = true)
    fun getMyGroups(
        userId: String,
        command: GetMyGroupsCommand,
    ): GroupListResponse {
        userService.getById(userId)
        val page = groupService.getJoinedGroupSummaries(userId, command)

        // 선택하지 않은 탭에도 개수가 보이므로 두 탭의 모임 수를 함께 센다.
        val groupCounts = groupService.countJoinedGroups(userId)

        // 다음 페이지 확인용으로 더 읽은 한 건은 사진 조회와 공약 집계에서 모두 제외한다.
        val groupIds = page.items.map { it.groupId }
        val coverImages = s3Service.getImagesByTargets(ImageTargetType.GROUP_COVER, groupIds)
        val promiseAchievements = when (command.status) {
            GroupStatus.ONGOING -> groupService.getGroupPromiseAchievements(groupIds)
            GroupStatus.ENDED -> emptyList()
        }

        return GroupListResponse.from(page, groupCounts, promiseAchievements, coverImages)
    }

    @Transactional(readOnly = true)
    fun getGroupDetail(
        userId: String,
        groupId: String,
    ): GroupDetailResponse {
        userService.getById(userId)

        // 없는 모임과 현재 참여하지 않은 모임은 여기서 거절한다. 멤버와 공약은 권한 확인 뒤 읽는다.
        val groupSummary = groupService.getJoinedGroupSummary(userId, groupId)
        val memberProfiles = groupService.getGroupMemberProfiles(groupId)
        // 화면 상단의 평균 달성률에만 쓴다. 종료된 모임은 달성률을 보여 주지 않으므로 공약과 인증 수를 읽지 않는다.
        val promiseAchievements = if (groupSummary.endedAt == null) {
            groupService.getGroupPromiseAchievements(listOf(groupId))
        } else {
            emptyList()
        }

        // 조회 권한을 확인한 모임의 대표 이미지와 현재 멤버의 프로필만 한 번에 읽는다.
        val images = s3Service.getImagesByTargetTypes(
            firstType = ImageTargetType.GROUP_COVER,
            firstIds = listOf(groupId),
            secondType = ImageTargetType.PROFILE,
            secondIds = memberProfiles.map { it.userId },
        )
        val coverImage = images[ImageTargetType.GROUP_COVER]?.get(groupId)
        val profileImages = images[ImageTargetType.PROFILE].orEmpty()

        return GroupDetailResponse.from(groupSummary, memberProfiles, promiseAchievements, coverImage, profileImages)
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

        // 이 페이지 인증의 사진을 한 번에 읽는다. 사진이 없는 인증은 결과에 없다.
        val verificationIds = verificationPage.items.map { it.verificationId }
        val images = s3Service.getImagesByTargets(ImageTargetType.VERIFICATION, verificationIds)

        return GroupVerificationListResponse.from(verificationPage, images)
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

    // 모임 한 행을 잠근 채 모임장인지 확인하고 종료 시각을 남긴다. 같은 행을 기다린 입장과 응원은 이 커밋 뒤 종료된 모임으로 거절된다.
    // 응답을 놓친 재요청도 같은 잠금 아래에서 성공으로 응답하고, 최초 종료 시각은 엔티티가 그대로 둔다.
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

    // 조회만 하므로 모임 행을 잠그지 않는다. 미리보기 뒤에 상태가 바뀌어도 실제 나가기가 잠금 아래에서 조건을 다시 판정한다.
    fun getLeavePreview(
        userId: String,
        groupId: String,
    ): GroupLeavePreviewResponse {
        // 토큰의 회원이 실제로 있는지 먼저 확인한다. 없으면 401이다.
        userService.getById(userId)

        // 팝업에 표시할 모임을 읽는다. 없는 모임과 모임 밖 회원은 404다.
        val group = groupService.getJoinedGroup(userId, groupId)

        // 지금 나갈 수 있는 참여인지 확인한다. 모임장과 종료된 모임은 409로 여기서 끝난다.
        val leavingGroupMember = groupService.getGroupMemberToLeave(group, userId)

        // 모임 이름은 모임 도메인에서, 사라질 공약과 인증, 응원 수는 공약 도메인에서 읽어 합친다.
        return GroupLeavePreviewResponse.from(group.name, promiseService.countGroupMemberRecords(leavingGroupMember))
    }

    // 권한 확인부터 코드 교체, 기록과 참여 삭제까지 한 트랜잭션으로 묶는다. 하나라도 실패하면 코드와 참여, 기록이 모두 그대로 남는다.
    @Transactional
    fun expelGroupMember(
        userId: String,
        groupId: String,
        groupMemberId: String,
    ): InviteCodeResponse {
        // 공약과 인증, 응원을 숨긴 시각은 모임 잠금을 기다린 시간과 관계없이 요청에 진입한 시각으로 남긴다.
        // 참여 행은 엔티티의 @SQLDelete가 DB의 statement_timestamp()로 삭제 시각을 따로 남긴다.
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

        return InviteCodeResponse.from(group)
    }

    // 참여 확인부터 기록과 참여 삭제까지 한 트랜잭션으로 묶는다. 초대 코드는 바꾸지 않는다.
    @Transactional
    fun leaveGroup(
        userId: String,
        groupId: String,
    ) {
        // 공약과 인증, 응원을 숨긴 시각은 모임 잠금을 기다린 시간과 관계없이 요청에 진입한 시각으로 남긴다.
        // 참여 행은 엔티티의 @SQLDelete가 DB의 statement_timestamp()로 삭제 시각을 따로 남긴다.
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        // 모임 한 행을 잠근 뒤 참여를 확인한다. 모임장의 내보내기나 종료와 겹쳐도 같은 행에서 차례를 기다리고 커밋이나 롤백 시 풀린다.
        val group = groupService.getGroupForUpdate(groupId)
        val leavingGroupMember = groupService.getGroupMemberToLeave(group, userId)

        // 공약 도메인의 기록을 먼저 숨긴 뒤 참여를 지운다. 같은 코드로 다시 입장해도 새 참여라 이전 기록과 이어지지 않는다.
        promiseService.deleteGroupMemberRecords(leavingGroupMember, requestedAt)
        groupService.deleteGroupMember(leavingGroupMember)
    }
}
