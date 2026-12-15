package proov.domain.verification.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.verification.dto.PromiseVerificationSummary
import proov.domain.verification.dto.VerificationCheerCount
import proov.domain.verification.dto.VerificationCursor
import proov.domain.verification.dto.VerificationRecord
import proov.domain.verification.dto.command.GetVerificationsCommand
import proov.domain.verification.dto.response.MyVerificationPageResponse
import proov.domain.verification.dto.response.PromiseVerificationsResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.dto.response.VerificationPageResponse
import proov.domain.verification.dto.response.VerificationRecordResponse
import proov.domain.verification.repository.VerificationRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 인증 기록을 페이지 단위로 읽어 화면 응답으로 묶는다. 회원과 조회 권한은 파사드가 먼저 확인한다.
@Service
class VerificationQueryService(
    private val verificationRepository: VerificationRepository,
    private val photoAttachmentService: PhotoAttachmentService,
) {
    // 공약 하나의 인증 내역을 최근에 남긴 순서로 한 페이지 읽는다.
    @Transactional(readOnly = true)
    fun getPromiseVerifications(
        promiseId: String,
        command: GetVerificationsCommand,
    ): VerificationPageResponse {
        // 요청한 건수보다 한 건 더 읽어 다음 페이지가 있는지 별도 COUNT 없이 판단한다.
        val fetchedRecords = verificationRepository.findPromiseRecords(
            promiseId,
            command.cursor,
            command.size + 1,
        )
        val records = fetchedRecords.take(command.size)
        val verificationIds = records.map { it.verificationId }
        val cheerCounts = countCheersByVerificationId(verificationIds)
        val photos = readPhotoByVerificationId(verificationIds)

        return VerificationPageResponse.of(
            toRecordResponses(records, cheerCounts, photos),
            nextRecordCursor(fetchedRecords, records),
        )
    }

    // 내가 인증을 남긴 공약을 최근에 인증한 순서로 읽고, 공약마다 최신 인증 몇 건을 함께 담는다.
    @Transactional(readOnly = true)
    fun getMyVerifications(
        userId: String,
        command: GetVerificationsCommand,
    ): MyVerificationPageResponse {
        // 공약 묶음도 한 건 더 읽어 다음 페이지가 있는지 판단한다.
        val fetchedSummaries = verificationRepository.findPromiseSummariesByAuthorId(
            userId,
            command.cursor,
            command.size + 1,
        )
        val summaries = fetchedSummaries.take(command.size)
        val fetchedRecords = findLatestRecords(summaries)
        val fetchedRecordsByPromiseId = fetchedRecords.groupBy { it.promiseId }
        val verificationIds = fetchedRecords.map { it.verificationId }
        val cheerCounts = countCheersByVerificationId(verificationIds)
        val photos = readPhotoByVerificationId(verificationIds)

        // 공약마다 보여 줄 건수만 남기고, 한 건 더 읽힌 공약에만 이어 읽을 커서를 붙인다.
        val promiseVerifications = summaries.map { summary ->
            val fetchedPromiseRecords = fetchedRecordsByPromiseId[summary.promiseId].orEmpty()
            val records = fetchedPromiseRecords.take(PREVIEW_RECORD_COUNT)

            PromiseVerificationsResponse.of(
                summary,
                toRecordResponses(records, cheerCounts, photos),
                nextRecordCursor(fetchedPromiseRecords, records),
            )
        }

        return MyVerificationPageResponse.of(
            promiseVerifications,
            nextPromiseCursor(fetchedSummaries, summaries),
        )
    }

    // 인증 한 건을 공약, 모임, 작성자, 받은 응원과 함께 읽는다.
    @Transactional(readOnly = true)
    fun getVerificationDetail(
        viewerId: String,
        verificationId: String,
    ): VerificationDetailResponse {
        // 같은 모임의 현재 참여자가 아니거나 삭제된 인증이면 결과가 없다. 없는 인증과 같은 오류로 응답해 존재를 드러내지 않는다.
        val detail = verificationRepository.findVisibleDetail(verificationId, viewerId)
            ?: throw CustomException(ErrorCode.VERIFICATION_NOT_FOUND)
        val verificationIds = listOf(verificationId)
        val cheerCounts = countCheersByVerificationId(verificationIds)[verificationId].orEmpty()
        val photo = readPhotoByVerificationId(verificationIds)[verificationId]

        return VerificationDetailResponse.from(detail, cheerCounts, photo, viewerId)
    }

    // 한 페이지에 담긴 공약 전체의 최신 인증을 한 번에 읽는다. 보여 줄 건수보다 한 건 더 읽어 이어 읽을 인증이 남았는지 확인한다.
    private fun findLatestRecords(
        summaries: List<PromiseVerificationSummary>,
    ): List<VerificationRecord> {
        // 인증을 남긴 공약이 없으면 조회를 보내지 않는다.
        if (summaries.isEmpty()) {
            return emptyList()
        }

        return verificationRepository.findLatestRecordsByPromiseIds(
            summaries.map { it.promiseId },
            PREVIEW_RECORD_COUNT + 1,
        )
    }

    // 인증마다 따로 조회하지 않고 읽은 인증 전체의 응원을 한 번에 센다. 같은 인증 안에서는 응원 카드 순서로 정렬한다.
    private fun countCheersByVerificationId(
        verificationIds: List<String>,
    ): Map<String, List<VerificationCheerCount>> {
        // 인증이 없는 페이지는 응원 조회를 보내지 않는다.
        if (verificationIds.isEmpty()) {
            return emptyMap()
        }

        return verificationRepository.countCheersByVerificationIds(verificationIds)
            .sortedBy { it.cheerType }
            .groupBy { it.verificationId }
    }

    // 인증 한 건에 연결한 사진은 한 장이다. 인증마다 따로 조회하지 않고 읽은 인증 전체의 사진을 한 번에 읽는다.
    private fun readPhotoByVerificationId(
        verificationIds: List<String>,
    ): Map<String, PhotoResponse> {
        return photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, verificationIds)
            .mapValues { it.value.first() }
    }

    private fun toRecordResponses(
        records: List<VerificationRecord>,
        cheerCounts: Map<String, List<VerificationCheerCount>>,
        photos: Map<String, PhotoResponse>,
    ): List<VerificationRecordResponse> {
        return records.map { record ->
            VerificationRecordResponse.from(
                record,
                cheerCounts[record.verificationId].orEmpty(),
                photos[record.verificationId],
            )
        }
    }

    // 한 건 더 읽힌 경우에만 이어 읽을 인증이 있다. 커서는 이번에 내려주는 마지막 인증을 가리킨다.
    private fun nextRecordCursor(
        fetchedRecords: List<VerificationRecord>,
        records: List<VerificationRecord>,
    ): VerificationCursor? {
        if (fetchedRecords.size <= records.size) {
            return null
        }
        val lastRecord = records.last()

        return VerificationCursor.of(lastRecord.verifiedAt, lastRecord.verificationId)
    }

    // 공약 묶음의 커서는 마지막 공약의 가장 최근 인증 시각과 공약 ID를 담는다.
    private fun nextPromiseCursor(
        fetchedSummaries: List<PromiseVerificationSummary>,
        summaries: List<PromiseVerificationSummary>,
    ): VerificationCursor? {
        if (fetchedSummaries.size <= summaries.size) {
            return null
        }
        val lastSummary = summaries.last()

        return VerificationCursor.of(lastSummary.latestVerifiedAt, lastSummary.promiseId)
    }

    companion object {
        private const val PREVIEW_RECORD_COUNT = 3
    }
}
