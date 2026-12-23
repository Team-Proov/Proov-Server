package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import java.time.Instant
import java.time.LocalDate

class GroupListResponse private constructor(
    val groups: List<GroupSummary>,
) {
    companion object {
        // 내 공약 수를 나누는 오늘은 파사드가 요청한 회원 시간대로 한 번 계산해 모든 모임 카드에 같이 쓴다.
        fun from(
            summaries: List<JoinedGroupSummaryProjection>,
            promises: List<GroupPromiseAchievementProjection>,
            today: LocalDate,
        ): GroupListResponse {
            val promisesByGroup = promises.groupBy { it.groupId }
            val groupSummaries = summaries.map { summary ->
                GroupSummary.from(
                    summary,
                    promisesByGroup[summary.groupId].orEmpty(),
                    today,
                )
            }

            return GroupListResponse(groupSummaries)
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

        @field:Schema(description = "이 모임에서 요청한 회원이 만든 공약 수. 기간이 끝난 공약 포함. 종료된 모임은 null")
        val myPromiseCount: Int?,

        @field:Schema(description = "요청한 회원 시간대의 오늘 기준으로 기간이 끝나지 않은 내 공약 수. 시작 전 공약과 오늘 끝나는 공약 포함. 공약 만들기 모임 선택 화면에서 '진행 중인 공약만'을 켰을 때 사용. 종료된 모임은 null")
        val myOngoingPromiseCount: Int?,

        @field:Schema(description = "모임 종료 일시. 진행 중인 모임은 null")
        val endedAt: Instant?,
    ) {
        companion object {
            fun from(
                groupSummary: JoinedGroupSummaryProjection,
                promises: List<GroupPromiseAchievementProjection>,
                today: LocalDate,
            ): GroupSummary {
                // 종료된 모임은 공약을 읽지 않았으므로 0%로 보이지 않게 값을 비운다.
                val averageAchievementRate = if (groupSummary.endedAt == null) {
                    GroupPromiseAchievementProjection.averageAchievementRate(promises)
                } else {
                    null
                }
                // 내 공약 수도 같은 이유로 종료된 모임은 0개가 아닌 null로 둔다.
                // 진행 중인 모임은 지금 참여 ID로 내 공약만 고른다. 삭제한 공약과 나가기 전 참여의 공약은 조회 결과에 없다.
                val myPromises = if (groupSummary.endedAt == null) {
                    promises.filter { it.groupMemberId == groupSummary.myGroupMemberId }
                } else {
                    null
                }
                // 종료일 당일까지 인증할 수 있으므로 오늘 끝나는 공약은 진행 중으로 센다. 시작 전 공약도 아직 끝나지 않았다.
                val myOngoingPromiseCount = myPromises?.count { !it.endsOn.isBefore(today) }

                return GroupSummary(
                    groupId = groupSummary.groupId,
                    groupName = groupSummary.groupName,
                    ownerNickname = groupSummary.ownerNickname,
                    currentMemberCount = groupSummary.currentMemberCount,
                    averageAchievementRate = averageAchievementRate,
                    myPromiseCount = myPromises?.size,
                    myOngoingPromiseCount = myOngoingPromiseCount,
                    endedAt = groupSummary.endedAt,
                )
            }
        }
    }
}
