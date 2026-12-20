package proov.domain.group.repository

import proov.domain.group.dto.projection.GroupMemberProfileProjection
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.group.entity.Group
import proov.domain.group.enums.GroupStatus
import java.time.Instant
import java.time.LocalDate

interface GroupRepositoryCustom {
    fun findJoinedGroupSummaries(
        viewerUserId: String,
        status: GroupStatus,
    ): List<JoinedGroupSummaryProjection>

    fun findJoinedGroupSummary(
        viewerUserId: String,
        groupId: String,
    ): JoinedGroupSummaryProjection?

    fun findJoinedGroup(
        viewerUserId: String,
        groupId: String,
    ): Group?

    fun existsOngoingByMemberUserId(
        userId: String,
    ): Boolean

    fun findGroupMemberProfiles(
        groupId: String,
    ): List<GroupMemberProfileProjection>

    fun findGroupPromiseAchievements(
        groupIds: List<String>,
    ): List<GroupPromiseAchievementProjection>

    fun findFriendPromiseCards(
        groupId: String,
        viewerUserId: String,
        cheerDate: LocalDate,
    ): List<GroupPromiseAchievementProjection>

    fun findMyPromiseAchievements(
        groupId: String,
        viewerUserId: String,
    ): List<GroupPromiseAchievementProjection>

    fun findGroupVerifications(
        groupId: String,
        dayStartsAt: Instant,
        nextDayStartsAt: Instant,
        cursor: String?,
        limit: Int,
    ): List<GroupVerificationRecordProjection>
}
