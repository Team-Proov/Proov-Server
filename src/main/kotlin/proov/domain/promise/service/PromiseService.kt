package proov.domain.promise.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.entity.Promise
import proov.domain.promise.repository.PromiseRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.LocalDate

@Service
class PromiseService(
    private val promiseRepository: PromiseRepository,
    private val clock: Clock,
) {
    // 파사드가 확인한 참여 ID로 공약을 저장한다. 응답 변환과 모임 조회는 이 서비스에서 하지 않는다.
    @Transactional
    fun create(
        command: CreatePromiseCommand,
        groupMemberId: String,
        today: LocalDate,
    ): Promise {
        val promise = Promise.create(
            groupMemberId = groupMemberId,
            title = command.title,
            weeklyTargetDays = command.weeklyTargetDays,
            dailyTargetCount = command.dailyTargetCount,
            startsOn = command.startsOn,
            endsOn = command.endsOn,
            today = today,
            verificationMethods = command.verificationMethods,
        )

        return promiseRepository.save(promise)
    }

    // 공약 한 행을 잠근 뒤 수정 횟수와 설정을 함께 변경해 동시 수정이 한도를 넘지 않게 한다.
    @Transactional
    fun update(
        command: UpdatePromiseCommand,
        today: LocalDate,
    ): Promise {
        val promise = promiseRepository.findForUpdate(command.promiseId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        promise.revise(
            title = command.title,
            weeklyTargetDays = command.weeklyTargetDays,
            dailyTargetCount = command.dailyTargetCount,
            startsOn = command.startsOn,
            endsOn = command.endsOn,
            today = today,
            verificationMethods = command.verificationMethods,
        )

        return promise
    }

    fun getGroupIdForOwner(
        userId: String,
        promiseId: String,
    ): String {
        val groupId = promiseRepository.findGroupIdByOwner(promiseId, userId)

        // 정상 요청은 모임 ID 한 값만 읽는다. 오류인 경우에만 없는 공약과 타인 공약을 구분한다.
        if (groupId != null) {
            return groupId
        }

        // 다른 회원의 공약이면 권한 오류로, 삭제되었거나 없는 공약이면 조회 오류로 구분한다.
        if (!promiseRepository.existsById(promiseId)) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }

        throw CustomException(ErrorCode.FORBIDDEN)
    }

    fun getGroupId(
        promiseId: String,
    ): String {
        return promiseRepository.findGroupId(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    @Transactional
    fun delete(
        promiseId: String,
    ) {
        val promise = promiseRepository.findForUpdate(promiseId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)

        // 삭제 잠금을 얻은 뒤의 UTC 시각이다. 24시간 판정과 모든 삭제 행에 같은 값을 사용한다.
        val deletionTime = clock.instant()
        val historyRetained = promise.shouldRetainVerificationHistory(deletionTime)

        // 생성 후 24시간 미만일 때만 인증과 응원도 함께 숨긴다.
        if (!historyRetained) {
            promiseRepository.deleteVerificationHistory(promiseId, deletionTime)
        }

        promiseRepository.deleteWithHistoryPolicy(promiseId, deletionTime, historyRetained)
    }
}
