package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupMemberProfileProjection
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import proov.domain.group.dto.projection.GroupPromiseCardProjection
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.group.enums.GroupMemberRole
import proov.global.common.pagination.CursorPage
import java.time.Instant
import java.time.LocalDate

@Schema(description = "모임 상세 화면과 더보기 메뉴, 멤버 관리 화면에 필요한 모임 정보")
class GroupDetailResponse private constructor(
    val groupId: String,
    val groupName: String,

    @field:Schema(description = "모임장을 포함한 최대 참여 인원")
    val maxMemberCount: Int,

    @field:Schema(description = "현재 참여 인원. 모임장 포함")
    val currentMemberCount: Long,

    @field:Schema(description = "모임 목록과 같은 모임 평균 달성률. 공약이 없으면 0")
    val averageAchievementRate: Int,

    @field:Schema(description = "모임 종료 일시. 진행 중인 모임은 null")
    val endedAt: Instant?,

    @field:Schema(description = "요청한 회원의 역할. 모임 종료하기와 모임 나가기 메뉴를 구분하는 기준")
    val myRole: GroupMemberRole,

    @field:Schema(description = "요청한 회원의 모임 참여 ID. 멤버 목록에서 나를 찾을 때 사용")
    val myGroupMemberId: String,

    @field:Schema(description = "현재 참여 중인 멤버. 모임장이 맨 앞이고 나머지는 참여한 순서")
    val members: List<MemberProfile>,

    @field:Schema(description = "요청한 회원이 만든 공약. 공약 생성 최신순")
    val myPromises: List<PromiseSummary>,

    @field:Schema(description = "다른 멤버가 만든 공약. 공약 생성 최신순")
    val friendPromises: List<FriendPromiseSummary>,

    @field:Schema(description = "요청한 회원의 시간대로 오늘 등록된 인증 첫 페이지. ID 최신순, 기본 20개")
    val todayVerifications: List<GroupVerificationResponse>,

    // 다음 인증은 모임 오늘의 인증 조회 API의 cursor로 이어 읽는다. 마지막 페이지면 null이다.
    val nextTodayVerificationsCursor: String?,
) {
    companion object {
        fun from(
            groupSummary: JoinedGroupSummaryProjection,
            members: List<GroupMemberProfileProjection>,
            promises: List<GroupPromiseCardProjection>,
            verificationPage: CursorPage<GroupVerificationRecordProjection>,
        ): GroupDetailResponse {
            val (myPromises, friendPromises) = promises.partition { it.achievement.groupMemberId == groupSummary.myGroupMemberId }

            return GroupDetailResponse(
                groupId = groupSummary.groupId,
                groupName = groupSummary.groupName,
                maxMemberCount = groupSummary.maxMemberCount,
                currentMemberCount = groupSummary.currentMemberCount,
                averageAchievementRate = GroupPromiseAchievementProjection.averageAchievementRate(promises.map { it.achievement }),
                endedAt = groupSummary.endedAt,
                myRole = groupSummary.myRole,
                myGroupMemberId = groupSummary.myGroupMemberId,
                members = members.map(MemberProfile::from),
                myPromises = myPromises.map { PromiseSummary.from(it.achievement) },
                friendPromises = friendPromises.map(FriendPromiseSummary::from),
                todayVerifications = verificationPage.items.map(GroupVerificationResponse::from),
                nextTodayVerificationsCursor = verificationPage.nextCursor,
            )
        }
    }

    // 상세 응답에서만 사용하는 멤버와 공약 카드다. 공유 인증 카드는 별도 DTO를 사용한다.
    @Schema(description = "멤버 관리 화면에 표시할 모임 멤버")
    class MemberProfile private constructor(
        @field:Schema(description = "회원 ID가 아닌 모임 참여 ID. 멤버 관리에서 대상 멤버를 가리킬 때 사용")
        val groupMemberId: String,

        val memberNickname: String,
        val memberRole: GroupMemberRole,
    ) {
        companion object {
            fun from(
                memberProfile: GroupMemberProfileProjection,
            ): MemberProfile {
                return MemberProfile(
                    groupMemberId = memberProfile.groupMemberId,
                    memberNickname = memberProfile.memberNickname,
                    memberRole = memberProfile.memberRole,
                )
            }
        }
    }

    @Schema(description = "모임 상세의 공약 탭에 표시할 공약 카드")
    class PromiseSummary private constructor(
        val promiseId: String,
        val promiseTitle: String,

        @field:Schema(description = "공약을 만든 멤버의 닉네임")
        val authorNickname: String,

        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,
        val startsOn: LocalDate,
        val endsOn: LocalDate,

        @field:Schema(description = "누적 인증 횟수를 전체 목표 인증 횟수로 나눠 반올림한 정수 백분율. 최대 100")
        val achievementRate: Int,
    ) {
        companion object {
            fun from(
                promiseAchievement: GroupPromiseAchievementProjection,
            ): PromiseSummary {
                return PromiseSummary(
                    promiseId = promiseAchievement.promiseId,
                    promiseTitle = promiseAchievement.promiseTitle,
                    authorNickname = promiseAchievement.authorNickname,
                    weeklyTargetDays = promiseAchievement.weeklyTargetDays,
                    dailyTargetCount = promiseAchievement.dailyTargetCount,
                    startsOn = promiseAchievement.startsOn,
                    endsOn = promiseAchievement.endsOn,
                    achievementRate = promiseAchievement.achievementRate(),
                )
            }
        }
    }
    // 친구 공약 카드에만 응원 버튼이 있어 내 공약 카드와 나눈다.
    @Schema(description = "모임의 친구의 공약 탭에 표시할 공약 카드")
    class FriendPromiseSummary private constructor(
        val promiseId: String,
        val promiseTitle: String,

        @field:Schema(description = "공약을 만든 멤버의 닉네임")
        val authorNickname: String,

        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,
        val startsOn: LocalDate,
        val endsOn: LocalDate,

        @field:Schema(description = "누적 인증 횟수를 전체 목표 인증 횟수로 나눠 반올림한 정수 백분율. 최대 100")
        val achievementRate: Int,

        @field:Schema(description = "요청한 회원이 이 공약에 오늘 직접 응원을 보냈는지 여부")
        val cheeredToday: Boolean,
    ) {
        companion object {
            fun from(
                promiseCard: GroupPromiseCardProjection,
            ): FriendPromiseSummary {
                val achievement = promiseCard.achievement

                return FriendPromiseSummary(
                    promiseId = achievement.promiseId,
                    promiseTitle = achievement.promiseTitle,
                    authorNickname = achievement.authorNickname,
                    weeklyTargetDays = achievement.weeklyTargetDays,
                    dailyTargetCount = achievement.dailyTargetCount,
                    startsOn = achievement.startsOn,
                    endsOn = achievement.endsOn,
                    achievementRate = achievement.achievementRate(),
                    cheeredToday = promiseCard.cheeredToday,
                )
            }
        }
    }
}
