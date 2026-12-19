package proov.domain.cheer.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.cheer.dto.projection.ReceivedCheerSummaryProjection
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.cheer.repository.CheerRepository
import proov.domain.verification.entity.Verification
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant
import java.time.ZoneId

@Service
class CheerService(
    private val cheerRepository: CheerRepository,
) {
    // 공약 응원은 보낸 회원의 날짜로 하루 한 번만 저장한다. 일광 절약 시간으로 23시간이나 25시간이어도 날짜로 구분한다.
    @Transactional
    fun sendPromiseCheer(
        senderUserId: String,
        promiseId: String,
        cheerType: CheerType,
        sentAt: Instant,
        senderTimeZone: ZoneId,
    ): Cheer {
        val cheer = Cheer.createForPromise(senderUserId, promiseId, cheerType, sentAt, sentAt.atZone(senderTimeZone).toLocalDate())

        return saveUnlessDuplicated(cheer, Cheer.DAILY_PROMISE_UNIQUE_CONSTRAINT, ErrorCode.CHEER_ALREADY_SENT_TODAY)
    }

    // 인증 응원은 날짜와 관계없이 인증마다 한 번만 저장한다.
    @Transactional
    fun sendVerificationCheer(
        senderUserId: String,
        verification: Verification,
        cheerType: CheerType,
        sentAt: Instant,
    ): Cheer {
        val cheer = Cheer.createForVerification(senderUserId, verification, cheerType, sentAt)

        return saveUnlessDuplicated(cheer, Cheer.VERIFICATION_UNIQUE_CONSTRAINT, ErrorCode.CHEER_ALREADY_SENT)
    }

    fun getPromiseReceivedCheers(
        viewerUserId: String,
        promiseId: String,
    ): List<ReceivedCheerSummaryProjection> {
        val summaries = cheerRepository.findPromiseReceivedCheers(viewerUserId, promiseId)

        // 접근 가능한 빈 공약은 0건 행을 반환한다. 결과 행 자체가 없으면 조회할 수 없는 공약이다.
        if (summaries.isEmpty()) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }

        return summaries
    }

    // 목록에 표시된 공약만 한 번에 확인한다. 카드마다 쿼리를 보내지 않는다.
    fun getCheeredPromiseIds(
        senderUserId: String,
        promiseIds: List<String>,
        requestedAt: Instant,
        senderTimeZone: ZoneId,
    ): Set<String> {
        if (promiseIds.isEmpty()) {
            return emptySet()
        }
        val today = requestedAt.atZone(senderTimeZone).toLocalDate()

        return cheerRepository.findCheeredPromiseIds(senderUserId, promiseIds, today)
    }

    // 현재 페이지에 있는 인증의 ID만 확인한다.
    fun getCheeredVerificationIds(
        senderUserId: String,
        verificationIds: List<String>,
    ): Set<String> {
        if (verificationIds.isEmpty()) {
            return emptySet()
        }

        return cheerRepository.findCheeredVerificationIds(senderUserId, verificationIds)
    }

    // 먼저 조회하지 않고 바로 저장한다. 중복이면 유니크 제약 위반을 응원 오류로 바꾼다.
    private fun saveUnlessDuplicated(
        cheer: Cheer,
        uniqueConstraint: String,
        errorCode: ErrorCode,
    ): Cheer {
        try {
            return cheerRepository.saveAndFlush(cheer)
        } catch (exception: DataIntegrityViolationException) {
            val constraintName = generateSequence<Throwable>(exception) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .firstOrNull()
                ?.constraintName
            if (constraintName != uniqueConstraint) {
                throw exception
            }

            throw CustomException(errorCode, cause = exception)
        }
    }
}
