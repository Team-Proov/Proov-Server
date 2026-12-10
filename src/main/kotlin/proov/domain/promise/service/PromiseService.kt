package proov.domain.promise.service

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.request.SavePromiseRequest
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMode
import proov.domain.promise.event.PromiseDeleted
import proov.domain.promise.repository.PromiseRepository
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

@Service
class PromiseService(
    private val promiseRepository: PromiseRepository,
    private val userRepository: UserRepository,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    @Transactional
    fun createPromise(
        userId: String,
        request: SavePromiseRequest,
    ): PromiseSavedResponse {
        val membershipId = requireOpenMembership(userId, request.groupId)
        val today = todayFor(userId)
        val promise = withValidSchedule {
            Promise.create(
                groupMemberId = membershipId,
                title = request.title,
                weeklyTargetDays = request.weeklyTargetDays,
                dailyTargetCount = request.dailyTargetCount,
                startsOn = request.startsOn,
                endsOn = request.endsOn,
                today = today,
                verificationMode = request.verificationMethods?.let(VerificationMode::from) ?: VerificationMode.TEXT,
            )
        }

        return PromiseSavedResponse.from(promiseRepository.save(promise))
    }

    @Transactional
    fun updatePromise(
        userId: String,
        promiseId: String,
        request: SavePromiseRequest,
    ): PromiseSavedResponse {
        // 동시 수정이 먼저 끝나면 그 결과의 출발 모임으로 이동 권한을 검사한다.
        val promise = requirePromiseForUpdate(promiseId)
        val membershipId = promiseRepository.lockDestinationMembership(
            userId,
            promise.groupMemberId,
            request.groupId,
        ) ?: throw CustomException(ErrorCode.FORBIDDEN)
        val today = todayFor(userId)
        withValidSchedule {
            promise.revise(
                groupMemberId = membershipId,
                title = request.title,
                weeklyTargetDays = request.weeklyTargetDays,
                dailyTargetCount = request.dailyTargetCount,
                startsOn = request.startsOn,
                endsOn = request.endsOn,
                today = today,
                verificationMode = request.verificationMethods?.let(VerificationMode::from) ?: promise.verificationMode,
            )
        }

        return PromiseSavedResponse.from(promise)
    }

    @Transactional
    fun deletePromise(
        userId: String,
        promiseId: String,
    ) {
        promiseRepository.delete(requireOwnedPromise(userId, promiseId))
        events.publishEvent(PromiseDeleted(promiseId))
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getPromiseDetail(
        userId: String,
        promiseId: String,
    ): PromiseDetailResponse {
        val promiseDetail = promiseRepository.findVisibleDetail(
            promiseId,
            userId,
        ) ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        val promise = promiseDetail.promise
        val zone = promiseDetail.ownerTimeZone ?: DEFAULT_TIME_ZONE
        val today = LocalDate.now(clock.withZone(zone))
        val activity = promiseRepository.summarizeActivity(promiseId, zone, today)
        val target = promise.targetVerificationCount()
        val percent = (activity.verificationCount * 100.0 / target).coerceAtMost(100.0).roundToInt()

        return PromiseDetailResponse(
            promiseId = promise.id,
            groupId = promiseDetail.groupId,
            groupName = promiseDetail.groupName,
            ownerNickname = promiseDetail.ownerNickname,
            mine = promiseDetail.ownerId == userId,
            title = promise.title,
            verificationMethods = promise.verificationMode.methods,
            startsOn = promise.startsOn,
            endsOn = promise.endsOn,
            weeklyTargetDays = promise.weeklyTargetDays,
            dailyTargetCount = promise.dailyTargetCount,
            revisionCount = promise.revisionCount,
            verificationCount = activity.verificationCount,
            targetVerificationCount = target,
            achievementRate = percent,
            currentStreakDays = activity.currentStreakDays,
        )
    }

    private fun requireOwnedPromise(
        userId: String,
        promiseId: String,
    ): Promise {
        // 공약 잠금 후 원래 모임의 참여도 확인한다. 동시에 수정한 요청은 최신 수정 횟수를 읽는다.
        val promise = requirePromiseForUpdate(promiseId)
        if (promiseRepository.lockOwnerMembership(promise.groupMemberId, userId) == null) {
            throw CustomException(ErrorCode.FORBIDDEN)
        }

        return promise
    }

    private fun requirePromiseForUpdate(
        promiseId: String,
    ): Promise {
        return promiseRepository.findForUpdate(promiseId) ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
    }

    private fun requireOpenMembership(
        userId: String,
        groupId: String,
    ): String {
        return promiseRepository.lockOpenMembership(userId, groupId) ?: throw CustomException(ErrorCode.FORBIDDEN)
    }

    private fun todayFor(
        userId: String,
    ): LocalDate {
        val owner = userRepository.findById(userId).orElseThrow { CustomException(ErrorCode.RESOURCE_NOT_FOUND) }

        return LocalDate.now(clock.withZone(owner.timeZone ?: DEFAULT_TIME_ZONE))
    }

    private inline fun <T> withValidSchedule(
        save: () -> T,
    ): T {
        return try {
            save()
        } catch (exception: Promise.RevisionLimitReached) {
            throw CustomException(
                ErrorCode.PROMISE_REVISION_LIMIT,
                cause = exception,
            )
        } catch (exception: IllegalArgumentException) {
            throw CustomException(
                ErrorCode.INVALID_INPUT,
                cause = exception,
            )
        } catch (exception: DateTimeException) {
            throw CustomException(
                ErrorCode.INVALID_INPUT,
                cause = exception,
            )
        }
    }

    companion object {
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
