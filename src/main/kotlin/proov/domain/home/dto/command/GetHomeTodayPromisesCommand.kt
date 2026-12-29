package proov.domain.home.dto.command

import proov.domain.home.enums.HomeTodayPromiseStatus

// 홈에 보여 주는 오늘의 공약 목록의 조회 조건이다. 상태가 null이면 전체를 조회한다.
class GetHomeTodayPromisesCommand private constructor(
    val status: HomeTodayPromiseStatus?,
) {
    companion object {
        fun of(
            status: HomeTodayPromiseStatus?,
        ): GetHomeTodayPromisesCommand {
            return GetHomeTodayPromisesCommand(status)
        }
    }
}
