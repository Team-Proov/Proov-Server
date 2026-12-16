package proov.domain.verification.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.domain.verification.dto.command.GetVerificationsCommand
import proov.domain.verification.dto.projection.PromiseVerificationsProjection
import proov.domain.verification.dto.projection.VerificationCountsProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationRecordProjection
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

    fun getPromiseVerifications(
        promiseId: String,
        command: GetVerificationsCommand,
    ): CursorPage<VerificationRecordProjection> {
        return verificationRepository.findPromiseRecords(promiseId, command.cursor, command.size)
    }

    fun getMyVerifications(
        userId: String,
        command: GetMyVerificationsCommand,
    ): CursorPage<PromiseVerificationsProjection> {
        return verificationRepository.findMyPromiseRecords(userId, command.cursor, command.size, command.recordSize)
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
