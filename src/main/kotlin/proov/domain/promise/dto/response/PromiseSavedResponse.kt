package proov.domain.promise.dto.response

import proov.domain.promise.entity.Promise
import java.time.LocalDate

data class PromiseSavedResponse(
    val promiseId: String,

    val startsOn: LocalDate,

    val endsOn: LocalDate,

    val revisionCount: Int,
) {
    companion object {
        fun from(promise: Promise): PromiseSavedResponse {
            return PromiseSavedResponse(
                promise.id,
                promise.startsOn,
                promise.endsOn,
                promise.revisionCount,
            )
        }
    }
}
