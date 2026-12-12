package proov.domain.group.dto.response

import proov.domain.group.enums.GroupMemberRole
import proov.domain.s3.dto.response.AttachedPhotoResponse
import java.time.Instant
import java.time.LocalDate

enum class GroupListStatus { ACTIVE, ENDED }

data class GroupListResponse(
    val groups: List<GroupSummaryResponse>,
    val hasNext: Boolean,
)

data class GroupSummaryResponse(
    val groupId: String,
    val name: String,
    val ownerNickname: String?,
    val memberCountExcludingOwner: Int,
    val capacity: Int,
    val myRole: GroupMemberRole,
    val joinedAt: Instant,
    val endedAt: Instant?,
    val averageProgressPercent: Int,
    val coverPhoto: AttachedPhotoResponse? = null,
)

data class GroupDetailResponse(
    val group: GroupSummaryResponse,
    val myGroupMemberId: String,
    val members: List<GroupParticipantResponse>,
    val myPromises: List<GroupPromiseResponse>,
    val friendPromises: List<GroupPromiseResponse>,
    val todayVerifications: List<GroupVerificationResponse>,
)

data class GroupParticipantResponse(
    val groupMemberId: String,
    val nickname: String,
    val role: GroupMemberRole,
    val profilePhoto: AttachedPhotoResponse? = null,
)

data class GroupPromiseResponse(
    val promiseId: String,
    val groupMemberId: String,
    val authorNickname: String,
    val title: String,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val progressPercent: Int,
)

data class GroupVerificationResponse(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val authorNickname: String,
    val content: String?,
    val verifiedAt: Instant,
    val photos: List<AttachedPhotoResponse> = emptyList(),
)
