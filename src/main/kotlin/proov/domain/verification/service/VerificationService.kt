package proov.domain.verification.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.verification.dto.VerificationCounts
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.entity.Verification
import proov.domain.verification.repository.VerificationRepository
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
        verifiedAt: Instant,
        verifiedOn: LocalDate,
    ): Verification {
        // 파사드가 잠근 공약의 현재 기간으로 판정한다. 시작일과 종료일 당일에도 인증할 수 있다.
        if (verifiedOn !in promise.startsOn..promise.endsOn) {
            throw CustomException(ErrorCode.VERIFICATION_OUTSIDE_PROMISE_PERIOD)
        }

        // 이 API는 글 인증만 받는다. 사진을 선택한 공약은 사진을 함께 받는 인증에서 처리한다.
        if (promise.verificationMethods != setOf(VerificationMethod.TEXT)) {
            throw CustomException(ErrorCode.VERIFICATION_METHOD_MISMATCH)
        }

        // 기간 판정에 쓴 요청 시각과 작성자 시간대의 날짜를 그대로 저장한다. 하루에 남길 수 있는 인증 횟수는 제한하지 않는다.
        return verificationRepository.save(
            Verification.create(promise.id, command.content, verifiedAt, verifiedOn),
        )
    }

    // 단일 COUNT 조회이므로 서비스 트랜잭션을 별도로 열지 않는다.
    fun countByPromiseId(
        promiseId: String,
    ): Long {
        return verificationRepository.countByPromiseId(promiseId)
    }

    // 파사드가 공약 행을 잠근 뒤 호출한다. 같은 공약의 등록이 차례로 읽으므로 동시에 등록해도 서로의 인증을 빠뜨리지 않는다.
    fun getVerificationCounts(
        promiseId: String,
        verifiedOn: LocalDate,
    ): VerificationCounts {
        // 하루는 인증할 때 저장한 작성자의 달력 날짜로 센다. 작성자가 시간대를 옮겨도 이미 남긴 인증의 날짜는 바뀌지 않는다.
        return VerificationCounts(
            verificationRepository.countByPromiseId(promiseId),
            verificationRepository.countByPromiseIdAndVerifiedOn(promiseId, verifiedOn),
        )
    }
}
