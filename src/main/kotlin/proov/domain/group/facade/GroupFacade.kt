package proov.domain.group.facade

import proov.domain.promise.service.PromiseService
import proov.domain.group.dto.response.GroupLeavePreviewResponse
import java.time.Clock
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.GroupJoinResult
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GetGroupVerificationsCommand
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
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
import proov.domain.s3.dto.response.ImageResponse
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
        val coverImage = getCoverImage(inviteCodeInfo.targetGroup.id)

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
                val coverImage = getCoverImage(inviteCodeInfo.targetGroup.id)
                val groupInfo = InviteCodeInfoResponse.from(inviteCodeInfo, coverImage)

                throw CustomException(
                    joinResult.errorCode,
                    data = GroupJoinRejectedResponse(groupInfo),
                )
            }
        }
    }

    @Transactional(readOnly = true)
    fun getMyGroups(
        userId: String,
        status: GroupStatus,
    ): GroupListResponse {
        userService.getById(userId)

        // 먼저 현재 참여한 모임을 고른다. 참여 모임이 없으면 공약 조회도 보내지 않는다.
        val groupSummaries = groupService.getJoinedGroupSummaries(userId, status)
        // 종료된 모임 탭은 달성률을 보여 주지 않으므로 공약과 인증 수를 읽지 않는다.
        val promiseAchievements = when (status) {
            GroupStatus.ONGOING -> groupService.getGroupPromiseAchievements(groupSummaries.map { it.groupId })
            GroupStatus.ENDED -> emptyList()
        }

        // 대표 이미지는 모임 수와 관계없이 한 번에 읽는다. 기본 이미지를 쓰는 모임은 결과에 없다.
        val groupIds = groupSummaries.map { it.groupId }
        val coverImages = getImages(ImageTargetType.GROUP_COVER, groupIds)

        return GroupListResponse.from(groupSummaries, promiseAchievements, coverImages)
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
        // 화면 상단의 평균 달성률과 탭의 공약 개수에만 쓴다. 공약 카드는 탭별 목록 API가 반환한다.
        val promiseAchievements = groupService.getGroupPromiseAchievements(listOf(groupId))

        // 사진은 대상 종류별로 한 번씩 읽어 참여자가 늘어도 조회 횟수가 같다.
        val coverImage = getCoverImage(groupId)
        val memberUserIds = memberProfiles.map { it.userId }
        val profileImages = getImages(ImageTargetType.PROFILE, memberUserIds)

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
        val images = getImages(ImageTargetType.VERIFICATION, verificationIds)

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

    // 조회만 하므로 모임 행을 잠그지 않는다. 미리보기 뒤에 상태가 바뀌어도 실제 나가기가 잠금 아래에서 조건을 다시 판정한다.
    fun getLeavePreview(
        userId: String,
        groupId: String,
    ): GroupLeavePreviewResponse {
        // 토큰의 회원이 실제로 있는지 먼저 확인한다. 없으면 401이다.
        userService.getById(userId)

        // 지금 나갈 수 있는 참여인지 확인한다. 모임 밖 회원은 404, 모임장과 종료된 모임은 409로 여기서 끝난다.
        val leavingGroupMember = groupService.getGroupMemberToLeave(userId, groupId)

        // 팝업에 표시할 모임 이름을 읽는다.
        val group = groupService.getJoinedGroup(userId, groupId)

        // 모임 이름은 모임 도메인에서, 사라질 공약과 인증, 응원 수는 공약 도메인에서 읽어 합친다.
        return GroupLeavePreviewResponse.from(group.name, promiseService.countGroupMemberRecords(leavingGroupMember))
    }

    // 모임 한 곳의 대표 이미지를 읽는다. 기본 이미지를 쓰는 모임은 null이다.
    private fun getCoverImage(
        groupId: String,
    ): ImageResponse? {
        val groupIds = listOf(groupId)

        return getImages(ImageTargetType.GROUP_COVER, groupIds)[groupId]
    }

    // 여기서 다루는 대상은 사진을 한 장만 가지므로 대상 ID마다 첫 장을 쓴다.
    private fun getImages(
        targetType: ImageTargetType,
        targetIds: List<String>,
    ): Map<String, ImageResponse> {
        return s3Service.getImagesByTargets(targetType, targetIds).mapValues { it.value.first() }
    }
}
