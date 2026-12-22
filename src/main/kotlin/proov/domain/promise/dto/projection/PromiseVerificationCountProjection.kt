package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate
import proov.domain.promise.entity.Promise

// 회원의 공약 한 건이다. 카드에 함께 보일 모임과 달성률에 넣는 인증 수를 같이 담는다.
data class PromiseVerificationCountProjection(
    val promise: Promise,
    val groupId: String,
    val groupName: String,

    // 달성률에 넣는 인증 수다. 하루 목표와 주간 목표까지만 센 수로, PromiseService가 날짜별 인증 수를 읽어 채운다.
    val achievedVerificationCount: Long,
) {
    // 저장소 조회는 공약과 모임만 읽는다. 인증은 PromiseService가 날짜별로 따로 읽어 상한을 적용하므로 여기서는 0으로 둔다.
    @QueryProjection
    constructor(
        promise: Promise,
        groupId: String,
        groupName: String,
    ) : this(
        promise,
        groupId,
        groupName,
        0L,
    )

    // 공약 전체 기간의 목표 대비 누적 인증 비율이다. 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다. 주간 평균과 공약 카드가 같은 값을 쓴다.
    fun achievementRate(): Int {
        return Promise.achievementRate(
            achievedVerificationCount,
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
