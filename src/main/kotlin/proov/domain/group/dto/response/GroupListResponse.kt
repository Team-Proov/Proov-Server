package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.s3.dto.response.ImageResponse
import java.time.Instant

class GroupListResponse private constructor(
    val groups: List<GroupSummary>,
) {
    companion object {
        fun from(
            summaries: List<JoinedGroupSummaryProjection>,
            promises: List<GroupPromiseAchievementProjection>,
            coverImages: Map<String, ImageResponse>,
        ): GroupListResponse {
            val promisesByGroup = promises.groupBy { it.groupId }

            // 대표 이미지가 없는 모임은 coverImages에 없어 null이 된다.
            val groups = summaries.map { summary ->
                GroupSummary.from(
                    summary,
                    promisesByGroup[summary.groupId].orEmpty(),
                    coverImages[summary.groupId],
                )
            }

            return GroupListResponse(groups)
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
                promises: List<GroupPromiseAchievementProjection>,
                coverImage: ImageResponse?,
            ): GroupSummary {
                // 종료된 모임은 공약을 읽지 않았으므로 0%로 보이지 않게 값을 비운다.
                val averageAchievementRate = if (groupSummary.endedAt == null) {
                    GroupPromiseAchievementProjection.averageAchievementRate(promises)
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
