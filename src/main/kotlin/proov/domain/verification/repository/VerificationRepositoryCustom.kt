package proov.domain.verification.repository

import proov.domain.verification.dto.projection.MyPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationLocalDateProjection
import proov.domain.verification.dto.projection.VerificationProjection
import java.time.LocalDate

// 조인과 집계가 필요한 인증 조회다. 구현은 VerificationRepositoryCustomImpl(QueryDSL)에 둔다.
// 목록을 읽는 세 메서드는 모두 최근 순(ID 내림차순)으로 읽고, 다음 페이지가 있는지는 호출한 서비스가 한 건 더 읽어 판단한다.
interface VerificationRepositoryCustom {
    // 여러 공약의 인증을 인증할 때 저장한 작성자 날짜로 조회 기간 안에서 읽는다. 현재 시간대로 과거 날짜를 다시 계산하지 않는다.
    fun findVerificationLocalDates(
        promiseIds: Collection<String>,
        periodStartsOn: LocalDate,
        periodEndsOn: LocalDate,
    ): List<VerificationLocalDateProjection>

    // 진행 중인 모임에 현재 참여 중인 회원이 작성자 날짜 기준으로 해당 날짜에 한 번 이상 인증한 공약 수를 센다.
    fun countVerifiedPromisesOn(
        userId: String,
        date: LocalDate,
    ): Long

    // 인증 한 건을 공약, 모임, 작성자, 응원 집계와 함께 읽는다. 조회자가 같은 모임의 현재 참여자가 아니면 null이다.
    fun findVisibleDetail(
        verificationId: String,
        viewerId: String,
    ): VerificationDetailProjection?

    // 공약 하나의 인증을 응원 집계와 함께 limit건 읽는다. cursor가 있으면 그 ID보다 오래된 인증부터 읽는다.
    fun findPromiseVerifications(
        promiseId: String,
        cursor: String?,
        limit: Int,
    ): List<VerificationProjection>

    // 회원이 인증을 한 건 이상 남긴 자기 공약을 최근에 인증한 순서로 limit건 읽는다.
    // cursor가 있으면 최신 인증 ID가 그보다 오래된 공약부터 읽는다.
    fun findMyPromiseSummaries(
        authorId: String,
        cursor: String?,
        limit: Int,
    ): List<MyPromiseVerificationSummaryProjection>

    // 여러 공약의 최신 인증을 공약마다 limitPerPromise건씩, 응원 집계와 함께 한 번에 읽는다.
    fun findLatestVerifications(
        promiseIds: List<String>,
        limitPerPromise: Int,
    ): List<VerificationProjection>

    // 조회자가 인증의 공약이 있는 모임에 지금 참여 중이면 공약 ID를, 인증이 없거나 볼 수 없으면 null을 반환한다.
    fun findPromiseIdByIdAndViewerId(
        verificationId: String,
        viewerUserId: String,
    ): String?
}
