package proov.domain.home.dto.request

import proov.domain.home.dto.command.GetHomeTodayPromisesCommand
import proov.domain.home.enums.HomeTodayPromiseStatus
import proov.global.common.extension.ofIgnoreCaseOrNull
import proov.global.common.validation.ValidEnum

// 전체 탭은 status를 보내지 않는다.
data class GetHomeTodayPromisesRequest(
    @field:ValidEnum(HomeTodayPromiseStatus::class)
    val status: String? = null,
) {
    fun toCommand(): GetHomeTodayPromisesCommand {
        return GetHomeTodayPromisesCommand.of(ofIgnoreCaseOrNull<HomeTodayPromiseStatus>(status))
    }
}
