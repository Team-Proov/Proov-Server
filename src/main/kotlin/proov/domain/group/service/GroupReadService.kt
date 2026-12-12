package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.response.GroupDetailResponse
import proov.domain.group.dto.response.GroupListResponse
import proov.domain.group.dto.response.GroupListStatus
import proov.domain.group.repository.GroupReadRepository
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

@Service
@Transactional(
    readOnly = true,
    isolation = Isolation.REPEATABLE_READ,
)
class GroupReadService(
    private val groupReadRepository: GroupReadRepository,
    private val clock: Clock,
    private val photoAttachmentService: PhotoAttachmentService,
) {
    fun getMyGroups(
        userId: String,
        status: GroupListStatus,
        page: Int,
        size: Int,
    ): GroupListResponse {
        val headers = groupReadRepository.findPage(
            userId,
            status,
            page.toLong() * size,
            size + 1,
        )
        val groups = headers.take(size).map { it.summary }
        val groupIds = groups.map { it.groupId }
        val covers = photoAttachmentService.readByTargets(PhotoTargetType.ROOM_COVER, groupIds)
        val progress = if (groups.isEmpty()) {
            emptyMap()
        } else {
            groupReadRepository.averageProgress(groupIds)
        }

        return GroupListResponse(
            groups = groups.map { group ->
                group.copy(
                    averageProgressPercent = progress[group.groupId] ?: 0,
                    coverPhoto = covers[group.groupId]?.singleOrNull(),
                )
            },
            hasNext = headers.size > size,
        )
    }

    fun getGroupDetail(
        userId: String,
        groupId: String,
    ): GroupDetailResponse {
        // 참여 정보와 본문을 한 스냅샷에서 읽어 탈퇴가 겹쳐도 다른 시점의 내용을 섞지 않는다.
        val header = groupReadRepository.findGroup(
            userId,
            groupId,
        ) ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        val viewerZone = header.viewerTimeZone ?: DEFAULT_TIME_ZONE
        val today = LocalDate.now(clock.withZone(viewerZone))
        val promises = groupReadRepository.findPromises(groupId)
        val (mine, friends) = promises.partition { it.promise.groupMemberId == header.viewerMemberId }

        // 참여가 확인된 상세 화면에 필요한 파일만 서명한다. 참여자 수와 관계없이 프로필 사진을 한 번에 찾는다.
        val cover = photoAttachmentService.readByTargets(
            PhotoTargetType.ROOM_COVER,
            listOf(groupId),
        )[groupId]?.singleOrNull()
        val members = groupReadRepository.findMembers(groupId)
        val profilePhotos = photoAttachmentService.readByTargets(
            PhotoTargetType.PROFILE,
            members.map { it.userId },
        )
        val verifications = groupReadRepository.findTodayVerifications(
            groupId,
            today.atStartOfDay(viewerZone).toInstant(),
            today.plusDays(1).atStartOfDay(viewerZone).toInstant(),
        )
        val albumPhotos = photoAttachmentService.readByTargets(
            PhotoTargetType.VERIFICATION,
            verifications.map { it.verificationId },
        )

        return GroupDetailResponse(
            group = header.summary.copy(
                averageProgressPercent = promises.firstOrNull()?.groupAveragePercent ?: 0,
                coverPhoto = cover,
            ),
            myGroupMemberId = header.viewerMemberId,
            members = members.map { row ->
                row.member.copy(profilePhoto = profilePhotos[row.userId]?.singleOrNull())
            },
            myPromises = mine.map { it.promise },
            friendPromises = friends.map { it.promise },
            todayVerifications = verifications.map { record ->
                record.copy(photos = albumPhotos[record.verificationId].orEmpty())
            },
        )
    }

    companion object {
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
