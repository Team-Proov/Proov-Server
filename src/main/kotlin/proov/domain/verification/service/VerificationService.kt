package proov.domain.verification.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.domain.verification.dto.command.GetPromiseVerificationsCommand
import proov.domain.verification.dto.projection.MyPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.VerificationCountsProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationProjection
import proov.domain.verification.entity.Verification
import proov.domain.verification.repository.VerificationRepository
import proov.global.common.pagination.CursorPage
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant
import java.time.LocalDate

@Service
class VerificationService(
    private val verificationRepository: VerificationRepository,
) {
    @Transactional
    fun createVerification(
        command: CreateVerificationCommand,
        promise: Promise,
        recordedAt: Instant,
        verificationDate: LocalDate,
    ): Verification {
        // 파사드에서 회원 시간대로 계산한 날짜를 잠근 공약의 기간과 비교한다. 양 끝 날짜 모두 포함한다.
        if (verificationDate !in promise.startsOn..promise.endsOn) {
            throw CustomException(ErrorCode.VERIFICATION_OUTSIDE_PROMISE_PERIOD)
        }

        // 공약에서 선택한 방식을 빠짐없이, 그리고 그 방식만 제출해야 한다. 글만 선택한 공약에 사진을 함께 보내거나
        // 글과 사진을 모두 선택한 공약에 하나만 보내면 거절한다.
        val submittedMethods = buildSet {
            if (command.content != null) {
                add(VerificationMethod.TEXT)
            }
            if (command.photoId != null) {
                add(VerificationMethod.PHOTO)
            }
        }
        if (promise.verificationMethods != submittedMethods) {
            throw CustomException(ErrorCode.VERIFICATION_METHOD_MISMATCH)
        }

        // 기간 판정에 쓴 요청 시각과 작성자 시간대의 날짜를 그대로 저장한다. 하루에 남길 수 있는 인증 횟수는 제한하지 않는다.
        // 사진은 파사드가 이 인증의 ID를 대상으로 같은 트랜잭션에서 연결한다.
        return verificationRepository.save(Verification.create(promise.id, command.content, recordedAt, verificationDate))
    }

    // 볼 수 없는 인증과 없는 인증을 구분하지 않아 인증이 있는지 드러내지 않는다.
    fun getPromiseIdForViewer(
        viewerUserId: String,
        verificationId: String,
    ): String {
        return verificationRepository.findPromiseIdByIdAndViewerId(verificationId, viewerUserId) ?: throw CustomException(ErrorCode.VERIFICATION_NOT_FOUND)
    }

    fun getVerification(
        verificationId: String,
        promiseId: String,
    ): Verification {
        return verificationRepository.findByIdAndPromiseId(verificationId, promiseId) ?: throw CustomException(ErrorCode.VERIFICATION_NOT_FOUND)
    }

    fun getPromiseVerifications(
        viewerUserId: String,
        command: GetPromiseVerificationsCommand,
    ): CursorPage<VerificationProjection> {
        // 다음 페이지가 있는지 알기 위해 요청한 건수보다 한 건 더 읽는다.
        val limit = command.size + 1
        val fetchedVerifications = verificationRepository.findPromiseVerifications(
            command.promiseId,
            viewerUserId,
            command.cursor,
            limit,
        )

        return CursorPage.of(fetchedVerifications, command.size) { it.verificationId }
    }

    // 나의 인증 기록에서 공약 묶음의 머리 정보 한 페이지다. 내가 인증을 남긴 공약을 최근에 인증한 순서로 읽는다.
    fun getMyPromiseSummaries(
        userId: String,
        command: GetMyVerificationsCommand,
    ): CursorPage<MyPromiseVerificationSummaryProjection> {
        // 다음 페이지가 있는지 알기 위해 요청한 건수보다 한 건 더 읽는다.
        val limit = command.size + 1
        val fetchedSummaries = verificationRepository.findMyPromiseSummaries(userId, command.cursor, limit)

        // 다음 공약 묶음은 이 페이지 마지막 공약의 최신 인증 ID보다 오래된 것부터 읽는다.
        return CursorPage.of(fetchedSummaries, command.size) { it.latestVerificationId }
    }

    // 나의 인증 기록에서 공약마다 함께 보여 줄 최신 인증이다. 공약 ID별 한 페이지씩 묶어 반환한다.
    fun getLatestVerificationPages(
        viewerUserId: String,
        promiseIds: List<String>,
        recordSize: Int,
    ): Map<String, CursorPage<VerificationProjection>> {
        // 인증을 남긴 공약이 없으면 조회를 보내지 않는다.
        if (promiseIds.isEmpty()) {
            return emptyMap()
        }

        // 공약마다 한 건 더 읽어, 그 공약에 이어 읽을 인증이 남았는지 함께 판단한다.
        val limitPerPromise = recordSize + 1
        val fetchedVerifications = verificationRepository.findLatestVerifications(promiseIds, viewerUserId, limitPerPromise)

        return fetchedVerifications.groupBy { it.promiseId }
            .mapValues { CursorPage.of(it.value, recordSize) { verification -> verification.verificationId } }
    }

    fun countByPromiseId(
        promiseId: String,
    ): Long {
        return verificationRepository.countByPromiseId(promiseId)
    }

    fun getVerificationDetail(
        viewerId: String,
        verificationId: String,
    ): VerificationDetailProjection {
        return verificationRepository.findVisibleDetail(verificationId, viewerId) ?: throw CustomException(ErrorCode.VERIFICATION_NOT_FOUND)
    }

    fun getVerificationCounts(
        promiseId: String,
        verificationDate: LocalDate,
    ): VerificationCountsProjection {
        return verificationRepository.countForPromise(promiseId, verificationDate)
    }
}
