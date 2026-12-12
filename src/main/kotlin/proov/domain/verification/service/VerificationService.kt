package proov.domain.verification.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.promise.repository.PromiseRepository
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.repository.UserRepository
import proov.domain.verification.dto.response.GroupedVerificationPageResponse
import proov.domain.verification.dto.response.PromiseVerificationGroupResponse
import proov.domain.verification.dto.response.VerificationCheerCount
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.dto.response.VerificationPageResponse
import proov.domain.verification.dto.response.VerificationRecordResponse
import proov.domain.verification.entity.Verification
import proov.domain.verification.model.VerificationCursor
import proov.domain.verification.repository.VerificationRecord
import proov.domain.verification.repository.VerificationRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class VerificationService(
    private val verificationRepository: VerificationRepository,
    private val promiseRepository: PromiseRepository,
    private val userRepository: UserRepository,
    private val photoAttachmentService: PhotoAttachmentService,
    private val clock: Clock,
) {
    // 회원을 먼저 잠가 탈퇴 및 다른 공약의 첫 인증과 직렬화한다. 공약과 참여 잠금은 공약 이동이나 모임 종료와 인증 등록의 순서를 보장한다.
    @Transactional
    fun createVerification(
        userId: String,
        promiseId: String,
        content: String?,
        photoId: UUID? = null,
    ): VerificationCreatedResponse {
        val owner = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        val promise = promiseRepository.findForUpdate(promiseId) ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        if (promiseRepository.lockOwnerMembership(promise.groupMemberId, userId) == null) {
            throw CustomException(ErrorCode.FORBIDDEN)
        }

        val methods = promise.verificationMode.methods
        if ((content != null) != (VerificationMethod.TEXT in methods) ||
            (photoId != null) != (VerificationMethod.PHOTO in methods)
        ) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        val verifiedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val zone = owner.timeZone ?: DEFAULT_TIME_ZONE
        val verifiedOn = verifiedAt.atZone(zone).toLocalDate()
        if (verifiedOn !in promise.startsOn..promise.endsOn) {
            throw CustomException(ErrorCode.VERIFICATION_OUTSIDE_PROMISE_PERIOD)
        }

        // 공약 쓰기 잠금을 보유한 상태에서 등록 직전의 전체 횟수와 회원 현지 날짜의 횟수를 한 번 읽는다.
        val counts = verificationRepository.countForResult(
            promiseId,
            verifiedOn.atStartOfDay(zone).toInstant(),
            verifiedOn.plusDays(1).atStartOfDay(zone).toInstant(),
        )
        val verification = Verification.create(promiseId, content, verifiedAt)
        verificationRepository.save(verification)
        // 첨부 소유권이나 업로드 상태가 맞지 않으면 인증과 첫 온보딩 변경도 함께 롤백한다.
        if (photoId != null) {
            photoAttachmentService.attach(userId, photoId, PhotoTargetType.VERIFICATION, verification.id)
        }
        owner.completeOnboarding()

        val target = promise.targetVerificationCount()
        val updatedCount = counts.total + 1

        return VerificationCreatedResponse(
            verificationId = verification.id,
            promiseId = promiseId,
            verifiedAt = verifiedAt,
            verifiedOn = verifiedOn,
            todayVerificationCount = counts.today + 1,
            dailyTargetCount = promise.dailyTargetCount,
            previousAchievementRate = Promise.achievementRate(counts.total, target),
            achievementRate = Promise.achievementRate(updatedCount, target),
        )
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getVerification(
        viewerId: String,
        verificationId: String,
    ): VerificationDetailResponse {
        val record = verificationRepository.findVisibleRecord(verificationId, viewerId)
            ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)

        return VerificationDetailResponse(
            record = toResponses(listOf(record)).single(),
            ownerNickname = record.ownerNickname,
            mine = record.ownerId == viewerId,
            myLastCheer = verificationRepository.findLastCheerByViewer(verificationId, viewerId),
        )
    }

    // 접근 확인과 페이지 조회가 같은 스냅샷을 사용해 그 사이의 탈퇴나 공약 이동으로 다른 모임의 기록을 보여주지 않는다.
    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getPromiseRecords(
        userId: String,
        promiseId: String,
        cursor: String?,
        size: Int,
    ): VerificationPageResponse {
        promiseRepository.findVisibleDetail(promiseId, userId) ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        val records = verificationRepository.findPromiseRecords(
            promiseId,
            VerificationCursor.parse(cursor),
            size + 1,
        )

        return page(records, size)
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getMyRecords(
        userId: String,
        cursor: String?,
        size: Int,
    ): VerificationPageResponse {
        val records = verificationRepository.findUserRecords(
            userId,
            VerificationCursor.parse(cursor),
            size + 1,
        )

        return page(records, size)
    }

    // 묶음과 미리보기, 응원 집계를 한 스냅샷에서 읽어 중간 가입 해제나 삭제가 섞이지 않게 한다.
    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getMyGroupedRecords(
        userId: String,
        cursor: String?,
        size: Int,
    ): GroupedVerificationPageResponse {
        val groups = verificationRepository.findUserGroups(
            userId,
            VerificationCursor.parse(cursor),
            size + 1,
        )
        val visible = groups.take(size)
        if (visible.isEmpty()) {
            return GroupedVerificationPageResponse(
                emptyList(),
                null,
            )
        }
        val records = verificationRepository.findGroupPreviews(
            visible.map { it.promiseId },
            PREVIEW_SIZE,
        )
        val previews = toResponses(records).groupBy { it.promiseId }
        val result = visible.map { group ->
            val preview = previews.getValue(group.promiseId)
            val nextRecordsCursor = if (group.recordCount > preview.size) {
                val last = preview.last()
                VerificationCursor(last.verifiedAt, last.verificationId).encode()
            } else {
                null
            }
            PromiseVerificationGroupResponse(
                promiseId = group.promiseId,
                promiseTitle = group.promiseTitle,
                groupId = group.groupId,
                groupName = group.groupName,
                verificationCount = group.recordCount,
                latestVerifiedAt = group.latestVerifiedAt,
                records = preview,
                nextRecordsCursor = nextRecordsCursor,
            )
        }
        val nextCursor = if (groups.size > size) {
            val last = visible.last()
            VerificationCursor(last.latestVerifiedAt, last.promiseId).encode()
        } else {
            null
        }

        return GroupedVerificationPageResponse(result, nextCursor)
    }

    private fun page(
        records: List<VerificationRecord>,
        size: Int,
    ): VerificationPageResponse {
        val visible = toResponses(records.take(size))
        val nextCursor = if (records.size > size) {
            val last = visible.last()
            VerificationCursor(last.verifiedAt, last.verificationId).encode()
        } else {
            null
        }

        return VerificationPageResponse(visible, nextCursor)
    }

    private fun toResponses(
        records: List<VerificationRecord>,
    ): List<VerificationRecordResponse> {
        if (records.isEmpty()) {
            return emptyList()
        }
        val ids = records.map { it.verificationId }
        val photos = photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, ids)
        val cheers = verificationRepository.countRecordCheers(ids)
            .groupBy(
                { it.verificationId },
                { VerificationCheerCount(it.type, it.count) },
            )

        return records.map { record ->
            VerificationRecordResponse(
                verificationId = record.verificationId,
                promiseId = record.promiseId,
                promiseTitle = record.promiseTitle,
                groupId = record.groupId,
                groupName = record.groupName,
                content = record.content,
                photo = photos[record.verificationId]?.single(),
                cheers = cheers[record.verificationId].orEmpty(),
                verifiedAt = record.verifiedAt,
                verifiedOn = record.verifiedAt.atZone(record.ownerTimeZone ?: DEFAULT_TIME_ZONE).toLocalDate(),
            )
        }
    }

    companion object {
        private const val PREVIEW_SIZE = 3
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
