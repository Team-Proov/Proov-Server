package proov.domain.verification.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.PromiseAchievementResult
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.verification.dto.VerificationStreakResult
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.domain.verification.dto.command.GetPromiseVerificationsCommand
import proov.domain.verification.dto.projection.MyPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationProjection
import proov.domain.verification.entity.Verification
import proov.domain.verification.policy.VerificationStreakPolicy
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
    // 공약마다 조회 기간에 남긴 인증을 모아 달성 현황을 만든다. 인증이 없는 공약도 결과에 넣는다.
    // 종료된 모임의 공약을 함께 다룰 때만 공약별 모임 종료일을 넘긴다.
    fun getPromiseAchievementsInPeriod(
        promises: List<Promise>,
        startDate: LocalDate,
        endDate: LocalDate,
        groupEndDates: Map<String, LocalDate?> = emptyMap(),
    ): List<PromiseAchievementResult> {
        // 대상 공약이 없으면 조회를 보내지 않는다.
        if (promises.isEmpty()) {
            return emptyList()
        }

        // 모든 공약의 날짜별 인증 수를 쿼리 한 번으로 읽어 공약별로 나눈다.
        val promiseIds = promises.map { it.id }
        val dailyCountsByPromiseId = verificationRepository.countDailyVerificationsBetween(promiseIds, startDate, endDate)
            .groupBy { it.promiseId }

        // 인증이 없는 공약은 집계 결과에 없으므로 빈 목록으로 만든다.
        return promises.map { promise ->
            PromiseAchievementResult.of(
                promise,
                dailyCountsByPromiseId[promise.id].orEmpty(),
                groupEndDates[promise.id],
            )
        }
    }

    // 공약 하나에 조회 기간 동안 남긴 인증 수를 날짜별로 센다. 인증이 없는 날짜는 결과에 없다.
    fun getDailyVerificationCounts(
        promiseId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<PromiseDailyVerificationCountProjection> {
        return verificationRepository.countDailyVerifications(promiseId, startDate, endDate)
    }

    @Transactional
    fun createVerification(
        command: CreateVerificationCommand,
        promise: Promise,
        recordedAtUtc: Instant,
        authorLocalDate: LocalDate,
    ): Verification {
        // 파사드에서 회원 시간대로 계산한 날짜를 잠근 공약의 기간과 비교한다. 양 끝 날짜 모두 포함한다.
        if (authorLocalDate !in promise.startsOn..promise.endsOn) {
            throw CustomException(ErrorCode.VERIFICATION_OUTSIDE_PROMISE_PERIOD)
        }

        // 공약에서 선택한 방식을 빠짐없이, 그리고 그 방식만 제출해야 한다. 글만 선택한 공약에 사진을 함께 보내거나
        // 글과 사진을 모두 선택한 공약에 하나만 보내면 거절한다.
        val submittedMethods = buildSet {
            if (command.content != null) {
                add(VerificationMethod.TEXT)
            }
            if (command.imageId != null) {
                add(VerificationMethod.PHOTO)
            }
        }
        if (promise.verificationMethods != submittedMethods) {
            throw CustomException(ErrorCode.VERIFICATION_METHOD_MISMATCH)
        }

        // 기간 판정에 쓴 요청 시각과 작성자 시간대의 날짜를 그대로 저장한다. 하루에 남길 수 있는 인증 횟수는 제한하지 않는다.
        // 사진은 파사드가 이 인증의 ID를 대상으로 같은 트랜잭션에서 연결한다.
        val verification = Verification.create(promise.id, command.content, recordedAtUtc, authorLocalDate)

        return verificationRepository.save(verification)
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
        command: GetPromiseVerificationsCommand,
    ): CursorPage<VerificationProjection> {
        // 다음 페이지가 있는지 알기 위해 요청한 건수보다 한 건 더 읽는다.
        val limit = command.size + 1
        val fetchedVerifications = verificationRepository.findPromiseVerifications(
            command.promiseId,
            command.cursor,
            limit,
        )

        return CursorPage.of(fetchedVerifications, command.size) { it.verificationId }
    }

    // 공약에 실제로 남긴 인증을 모두 센다. 달성률 목표를 넘긴 인증과 다른 페이지의 인증도 포함한다.
    fun countPromiseVerifications(
        promiseId: String,
    ): Long {
        return verificationRepository.countByPromiseId(promiseId)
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
        promiseIds: List<String>,
        recordSize: Int,
    ): Map<String, CursorPage<VerificationProjection>> {
        // 인증을 남긴 공약이 없으면 조회를 보내지 않는다.
        if (promiseIds.isEmpty()) {
            return emptyMap()
        }

        // 공약마다 한 건 더 읽어, 그 공약에 이어 읽을 인증이 남았는지 함께 판단한다.
        val limitPerPromise = recordSize + 1
        val fetchedVerifications = verificationRepository.findLatestVerifications(promiseIds, limitPerPromise)

        return fetchedVerifications.groupBy { it.promiseId }
            .mapValues { CursorPage.of(it.value, recordSize) { verification -> verification.verificationId } }
    }

    // 최고 기록을 따로 저장하지 않고 조회할 때마다 남아 있는 인증으로 다시 계산한다.
    // 파사드의 읽기 전용 트랜잭션에 참여하며 조회는 한 번만 한다.
    fun getVerificationStreak(
        userId: String,
        today: LocalDate,
    ): VerificationStreakResult {
        // 인증한 순간 작성자의 시간대로 저장한 날짜를 그대로 센다. 인증 시각을 지금의 시간대로 다시 바꾸지 않으므로
        // 회원이 시간대를 옮겨도 지난 인증의 날짜와 최고 기록은 달라지지 않는다.
        // 같은 날 여러 번, 여러 공약에 인증해도 날짜는 하나만 온다. 어느 공약이든 하루 한 번 인증하면 그날은 이어진 것으로 센다.
        val verificationDates = verificationRepository.findVerificationDatesByUserId(userId)

        // 두 값 모두 위에서 읽은 날짜만으로 계산한다. 추가 조회는 없고, 오늘 날짜는 현재 연속 일수에만 필요하다.
        val currentStreakDays = VerificationStreakPolicy.currentStreakDays(verificationDates, today)
        val longestStreakDays = VerificationStreakPolicy.longestStreakDays(verificationDates)

        return VerificationStreakResult(currentStreakDays, longestStreakDays)
    }

    fun getVerificationDetail(
        viewerId: String,
        verificationId: String,
    ): VerificationDetailProjection {
        return verificationRepository.findVisibleDetail(verificationId, viewerId) ?: throw CustomException(ErrorCode.VERIFICATION_NOT_FOUND)
    }
}
