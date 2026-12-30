package proov.domain.group.repository

import proov.domain.group.dto.projection.GroupMemberProfileProjection
import proov.domain.group.dto.projection.GroupPromiseProjection
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.domain.group.dto.projection.JoinedGroupCountsProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.group.entity.Group
import proov.domain.group.enums.GroupStatus
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import java.time.Instant
import java.time.LocalDate

interface GroupRepositoryCustom {
    // 진행 중은 최근 참여순, 종료는 최근 종료순으로 최대 limit개 읽는다. cursor는 마지막으로 본 모임의 내 참여 ID다.
    fun findJoinedGroupSummaries(
        viewerUserId: String,
        status: GroupStatus,
        cursor: String?,
        limit: Int,
    ): List<JoinedGroupSummaryProjection>

    // 회원이 지금 참여 중인 모임을 진행 중과 종료로 나눠 한 번에 센다.
    fun countJoinedGroups(
        userId: String,
    ): JoinedGroupCountsProjection

    fun findJoinedGroupSummary(
        viewerUserId: String,
        groupId: String,
    ): JoinedGroupSummaryProjection?

    fun findJoinedGroup(
        viewerUserId: String,
        groupId: String,
    ): Group?

    fun findGroupMemberProfiles(
        groupId: String,
    ): List<GroupMemberProfileProjection>

    fun findGroupPromises(
        groupIds: List<String>,
    ): List<GroupPromiseProjection>

    fun findFriendPromises(
        groupId: String,
        viewerUserId: String,
        cheerDate: LocalDate,
    ): List<GroupPromiseProjection>

    fun findMyPromises(
        groupId: String,
        viewerUserId: String,
    ): List<GroupPromiseProjection>

    // 여러 공약의 인증을 공약과 작성자 날짜별 개수로 읽는다. 달성률에 하루 목표와 주간 목표 상한을 적용하는 데 쓴다.
    fun countDailyVerifications(
        promiseIds: List<String>,
    ): List<PromiseDailyVerificationCountProjection>

    fun findGroupVerifications(
        groupId: String,
        dayStartsAt: Instant,
        nextDayStartsAt: Instant,
        cursor: String?,
        limit: Int,
    ): List<GroupVerificationRecordProjection>
}
