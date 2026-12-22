package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate
import proov.domain.promise.entity.Promise

// 회원의 공약 한 건이다. 카드에 함께 보일 모임과 달성률에 쓰는 누적 인증 수를 같이 읽는다.
data class PromiseVerificationCountProjection @QueryProjection constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
) {
    // 공약 전체 기간의 목표 대비 누적 인증 비율이다. 주간 평균과 공약 카드가 같은 값을 쓴다.
    fun achievementRate(): Int {
        return Promise.achievementRate(
            verificationCount,
            promise.currentTargetVerificationCount(),
        )
    }

    // 시작일과 종료일 당일을 포함해 해당 날짜가 공약 기간 안인지 확인한다.
    fun isOngoingOn(
        date: LocalDate,
    ): Boolean {
        return date in promise.startsOn..promise.endsOn
    }
}
