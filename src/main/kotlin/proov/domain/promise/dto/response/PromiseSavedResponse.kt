package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.entity.Group
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

// 생성 완료 카드와 수정 완료 화면이 실제 저장된 설정을 그대로 사용한다.
class PromiseSavedResponse private constructor(
    val promiseId: String,
    val groupId: String,
    val groupName: String,
    val promiseTitle: String,
    val verificationMethods: Set<VerificationMethod>,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,

    @field:Schema(description = "공약의 마지막 인증일. 시작일과 이 날짜를 모두 포함")
    val endsOn: LocalDate,

    val revisionCount: Int,
    val remainingRevisionCount: Int,
) {
    companion object {
        fun from(
            promise: Promise,
            group: Group,
        ): PromiseSavedResponse {
            return PromiseSavedResponse(
                promiseId = promise.id,
                groupId = group.id,
                groupName = group.name,
                promiseTitle = promise.title,
                verificationMethods = promise.verificationMethods.toSet(),
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                revisionCount = promise.revisionCount,
                remainingRevisionCount = Promise.MAX_REVISIONS - promise.revisionCount,
            )
        }
    }
}
