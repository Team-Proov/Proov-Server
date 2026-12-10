package proov.domain.verification.dto.response

import proov.domain.cheer.enums.CheerType
import proov.domain.s3.dto.response.AttachedPhotoResponse
import java.time.Instant
import java.time.LocalDate

data class VerificationCreatedResponse(
    val verificationId: String,
    val promiseId: String,
    val verifiedAt: Instant,
    val verifiedOn: LocalDate,
    val todayVerificationCount: Long,
    val dailyTargetCount: Int,
    val previousAchievementRate: Int,
    val achievementRate: Int,
)

data class VerificationDetailResponse(
    val record: VerificationRecordResponse,
    val ownerNickname: String,
    val mine: Boolean,
    val myLastCheer: SentVerificationCheer?,
)

data class SentVerificationCheer(
    val type: CheerType,
    val sentAt: Instant,
)

data class VerificationRecordResponse(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val content: String?,
    val photo: AttachedPhotoResponse?,
    val cheers: List<VerificationCheerCount>,
    val verifiedAt: Instant,
    val verifiedOn: LocalDate,
)

data class VerificationCheerCount(
    val type: CheerType,
    val count: Long,
)

data class PromiseVerificationGroupResponse(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
    val latestVerifiedAt: Instant,
    val records: List<VerificationRecordResponse>,
    val nextRecordsCursor: String?,
)

data class GroupedVerificationPageResponse(
    val groups: List<PromiseVerificationGroupResponse>,
    val nextCursor: String?,
)

data class VerificationPageResponse(
    val records: List<VerificationRecordResponse>,
    val nextCursor: String?,
)
