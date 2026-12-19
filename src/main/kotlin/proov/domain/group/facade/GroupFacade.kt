package proov.domain.group.facade

import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.dto.response.PhotoResponse
import java.time.Clock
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
import proov.domain.group.dto.response.GroupUpdatedResponse
import proov.domain.group.dto.response.GroupVerificationListResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.dto.response.InviteCodeResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.enums.GroupStatus
import proov.domain.group.service.GroupService
import proov.domain.user.service.UserService
import proov.global.common.pagination.CursorPage
import proov.global.common.time.TimeZones

// 회원 정책 확인과 모임 처리를 연결한다. 회원 관련 조건이 늘어나도 모임 서비스가 회원 저장소를 직접 다루지 않는다.
@Component
class GroupFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val clock: Clock,
    private val photoAttachmentService: PhotoAttachmentService,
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
        if (command.coverPhotoId != null) {
            photoAttachmentService.attach(userId, command.coverPhotoId, PhotoTargetType.GROUP_COVER, createdGroup.groupId)
        }

        return createdGroup
    }

    fun getInviteCodeInfo(
        userId: String,
        command: GetInviteCodeInfoCommand,
    ): InviteCodeInfoResponse {
        val inviteCodeInfo = groupService.getInviteCodeInfo(userId, command)

        return InviteCodeInfoResponse.from(inviteCodeInfo, getCoverPhoto(inviteCodeInfo.targetGroup.id))
    }

    // 회원 확인부터 입장 판정과 참여 저장까지 한 트랜잭션으로 묶고, 모임 행 잠금도 이 경계가 끝날 때 해제한다.
    @Transactional
    fun joinGroup(
        userId: String,
        command: JoinGroupCommand,
    ): JoinedGroupResponse {
        userService.getById(userId)

        return groupService.join(userId, command, ::getCoverPhoto)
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

        val coverPhotos = getPhotos(PhotoTargetType.GROUP_COVER, groupSummaries.map { it.groupId })

        return GroupListResponse.from(groupSummaries, promiseAchievements, coverPhotos)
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

        // 사진은 대상 종류별로 한 번씩 읽어 참여자나 인증 수가 늘어도 조회 횟수가 같다.
        val coverPhoto = getCoverPhoto(groupId)
        val profilePhotos = getPhotos(PhotoTargetType.PROFILE, memberProfiles.map { it.userId })
        val verificationPhotos = getPhotos(PhotoTargetType.VERIFICATION, verificationPage.items.map { it.verificationId })

        return GroupDetailResponse.from(
            groupSummary,
            memberProfiles,
            promiseAchievements,
            verificationPage,
            coverPhoto,
            profilePhotos,
            verificationPhotos,
        )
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

        val photos = getPhotos(PhotoTargetType.VERIFICATION, verificationPage.items.map { it.verificationId })

        return GroupVerificationListResponse.from(verificationPage, photos)
    }

    // 모임 행 잠금부터 권한과 정원 확인, 저장까지 한 트랜잭션으로 묶는다. 입장이 같은 행에서 기다리므로 인원 판단이 어긋나지 않는다.
    @Transactional
    fun updateGroup(
        userId: String,
        command: UpdateGroupCommand,
    ): GroupUpdatedResponse {
        userService.getById(userId)

        val group = groupService.updateGroup(userId, command)

        // 모임 행을 잠근 동안 바꾸므로 같은 모임의 동시 교체가 차례를 기다리고, 사진 행은 모임 행 다음에 잠근다.
        // 사진을 쓸 수 없으면 이름과 정원 변경도 함께 롤백된다.
        if (command.changesCoverPhoto) {
            if (command.coverPhotoId == null) {
                photoAttachmentService.detachAll(PhotoTargetType.GROUP_COVER, group.id)
            } else {
                photoAttachmentService.replaceSingle(userId, command.coverPhotoId, PhotoTargetType.GROUP_COVER, group.id)
            }
        }

        return GroupUpdatedResponse.from(group, getCoverPhoto(group.id))
    }

    // 모임 한 곳의 대표 이미지를 읽는다. 기본 이미지를 쓰는 모임은 null이다.
    private fun getCoverPhoto(
        groupId: String,
    ): PhotoResponse? {
        return getPhotos(PhotoTargetType.GROUP_COVER, listOf(groupId))[groupId]
    }

    // 여기서 다루는 대상은 사진을 한 장만 가지므로 대상 ID마다 첫 장을 쓴다.
    private fun getPhotos(
        targetType: PhotoTargetType,
        targetIds: List<String>,
    ): Map<String, PhotoResponse> {
        return photoAttachmentService.readByTargets(targetType, targetIds).mapValues { it.value.first() }
    }
}
