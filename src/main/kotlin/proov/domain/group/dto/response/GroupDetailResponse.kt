package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.GroupPromiseAchievementResult
import proov.domain.group.dto.projection.GroupMemberProfileProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.group.enums.GroupMemberRole
import proov.domain.s3.dto.response.ImageResponse
import java.time.Instant

@Schema(description = "모임 상세 화면과 더보기 메뉴, 멤버 관리 화면에 필요한 모임 정보")
class GroupDetailResponse private constructor(
    val groupId: String,
    val groupName: String,

    @field:Schema(description = "모임장 닉네임. 모임장 참여가 남아 있지 않은 모임은 null")
    val ownerNickname: String?,

    @field:Schema(description = "모임 대표 이미지. 기본 이미지면 null")
    val coverImage: ImageResponse?,

    @field:Schema(description = "모임장을 포함한 최대 참여 인원")
    val maxMemberCount: Int,

    @field:Schema(description = "현재 참여 인원. 모임장 포함")
    val currentMemberCount: Long,

    @field:Schema(description = "모임 목록과 같은 모임 평균 달성률. 공약이 없으면 0, 종료된 모임은 null")
    val averageAchievementRate: Int?,

    @field:Schema(description = "모임 종료 일시. 진행 중인 모임은 null")
    val endedAt: Instant?,

    @field:Schema(description = "요청한 회원의 역할. 모임 종료하기와 모임 나가기 메뉴를 구분하는 기준")
    val myRole: GroupMemberRole,

    @field:Schema(description = "요청한 회원의 모임 참여 ID. 멤버 목록에서 나를 찾을 때 사용")
    val myGroupMemberId: String,

    @field:Schema(description = "현재 참여 중인 멤버. 모임장이 맨 앞이고 나머지는 참여한 순서")
    val members: List<MemberProfile>,
) {
    companion object {
        fun from(
            groupSummary: JoinedGroupSummaryProjection,
            members: List<GroupMemberProfileProjection>,
            promiseAchievements: List<GroupPromiseAchievementResult>,
            coverImage: ImageResponse?,
            profileImages: Map<String, ImageResponse>,
        ): GroupDetailResponse {
            // 종료된 모임은 인증과 응원 기록만 보여 주고 달성률은 제공하지 않는다.
            val averageAchievementRate = if (groupSummary.endedAt == null) {
                GroupPromiseAchievementResult.averageAchievementRate(promiseAchievements)
            } else {
                null
            }

            return GroupDetailResponse(
                groupId = groupSummary.groupId,
                groupName = groupSummary.groupName,
                ownerNickname = groupSummary.ownerNickname,
                coverImage = coverImage,
                maxMemberCount = groupSummary.maxMemberCount,
                currentMemberCount = groupSummary.currentMemberCount,
                averageAchievementRate = averageAchievementRate,
                endedAt = groupSummary.endedAt,
                myRole = groupSummary.myRole,
                myGroupMemberId = groupSummary.myGroupMemberId,
                members = members.map { MemberProfile.from(it, profileImages[it.userId]) },
            )
        }
    }

    // 상세 응답에서만 사용하는 멤버 카드다. 공약과 인증 카드는 각 목록 API의 DTO를 사용한다.
    @Schema(description = "멤버 관리 화면에 표시할 모임 멤버")
    class MemberProfile private constructor(
        @field:Schema(description = "회원 ID가 아닌 모임 참여 ID. 멤버 관리에서 대상 멤버를 가리킬 때 사용")
        val groupMemberId: String,

        val memberNickname: String,
        val memberRole: GroupMemberRole,

        @field:Schema(description = "멤버 프로필 사진. 기본 이미지면 null")
        val profileImage: ImageResponse?,
    ) {
        companion object {
            fun from(
                memberProfile: GroupMemberProfileProjection,
                profileImage: ImageResponse?,
            ): MemberProfile {
                return MemberProfile(
                    groupMemberId = memberProfile.groupMemberId,
                    memberNickname = memberProfile.memberNickname,
                    memberRole = memberProfile.memberRole,
                    profileImage = profileImage,
                )
            }
        }
    }
}
