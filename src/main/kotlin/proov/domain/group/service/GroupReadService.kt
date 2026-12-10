package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.response.GroupDetailResponse
import proov.domain.group.dto.response.GroupListResponse
import proov.domain.group.dto.response.GroupListStatus
import proov.domain.group.repository.GroupReadRepository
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
        val progress = if (groups.isEmpty()) {
            emptyMap()
        } else {
            groupReadRepository.averageProgress(groups.map { it.groupId })
        }

        return GroupListResponse(
            groups = groups.map { it.copy(averageProgressPercent = progress[it.groupId] ?: 0) },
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

        return GroupDetailResponse(
            group = header.summary.copy(averageProgressPercent = promises.firstOrNull()?.groupAveragePercent ?: 0),
            myGroupMemberId = header.viewerMemberId,
            members = groupReadRepository.findMembers(groupId),
            myPromises = mine.map { it.promise },
            friendPromises = friends.map { it.promise },
            todayVerifications = groupReadRepository.findTodayVerifications(
                groupId,
                today.atStartOfDay(viewerZone).toInstant(),
                today.plusDays(1).atStartOfDay(viewerZone).toInstant(),
            ),
        )
    }

    companion object {
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
