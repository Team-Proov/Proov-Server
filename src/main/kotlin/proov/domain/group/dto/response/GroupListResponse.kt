package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.GroupPromiseAchievementResult
import proov.domain.group.dto.projection.JoinedGroupCountsProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.s3.dto.response.ImageResponse
import proov.global.common.pagination.CursorPage
import java.time.Instant

// 선택한 탭의 모임 카드 한 페이지다.
class GroupListResponse private constructor(
    @field:Schema(description = "참여 중인 진행 중 모임 전체 수. 조회한 탭과 페이지에 관계없이 같은 값")
    val ongoingGroupCount: Long,

    @field:Schema(description = "참여 중인 종료된 모임 전체 수. 조회한 탭과 페이지에 관계없이 같은 값")
    val endedGroupCount: Long,
    val groups: List<GroupSummary>,

    @field:Schema(description = "같은 탭의 다음 조회에 사용할 마지막 참여 ID. 마지막 페이지면 null")
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<JoinedGroupSummaryProjection>,
            groupCounts: JoinedGroupCountsProjection,
            promiseAchievements: List<GroupPromiseAchievementResult>,
            coverImages: Map<String, ImageResponse>,
        ): GroupListResponse {
            val achievementsByGroupId = promiseAchievements.groupBy { it.promise.groupId }
            val groups = page.items.map { groupSummary ->
                val groupAchievements = achievementsByGroupId[groupSummary.groupId].orEmpty()

                GroupSummary.from(groupSummary, groupAchievements, coverImages[groupSummary.groupId])
            }

            return GroupListResponse(
                ongoingGroupCount = groupCounts.ongoingGroupCount,
                endedGroupCount = groupCounts.endedGroupCount,
                groups = groups,
                nextCursor = page.nextCursor,
            )
        }
    }

    // 이 목록 응답에서만 쓰는 모임 카드다.
    @Schema(description = "모임 목록에 표시할 모임 카드")
    class GroupSummary private constructor(
        val groupId: String,
        val groupName: String,

        @field:Schema(description = "모임장 닉네임. 모임장 참여가 남아 있지 않은 모임은 null")
        val ownerNickname: String?,

        @field:Schema(description = "현재 참여 인원. 모임장 포함")
        val currentMemberCount: Long,

        @field:Schema(description = "현재 참여자의 공약별 달성률을 평균해 반올림한 정수 백분율. 공약이 없으면 0, 종료된 모임은 null")
        val averageAchievementRate: Int?,

        @field:Schema(description = "모임 종료 일시. 진행 중인 모임은 null")
        val endedAt: Instant?,

        @field:Schema(description = "모임 대표 이미지. 기본 이미지면 null")
        val coverImage: ImageResponse?,
    ) {
        companion object {
            fun from(
                groupSummary: JoinedGroupSummaryProjection,
                promiseAchievements: List<GroupPromiseAchievementResult>,
                coverImage: ImageResponse?,
            ): GroupSummary {
                // 종료된 모임은 공약을 읽지 않았으므로 0%로 보이지 않게 값을 비운다.
                val averageAchievementRate = if (groupSummary.endedAt == null) {
                    GroupPromiseAchievementResult.averageAchievementRate(promiseAchievements)
                } else {
                    null
                }

                return GroupSummary(
                    groupId = groupSummary.groupId,
                    groupName = groupSummary.groupName,
                    ownerNickname = groupSummary.ownerNickname,
                    currentMemberCount = groupSummary.currentMemberCount,
                    averageAchievementRate = averageAchievementRate,
                    endedAt = groupSummary.endedAt,
                    coverImage = coverImage,
                )
            }
        }
    }
}
