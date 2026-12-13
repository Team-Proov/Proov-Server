package proov.domain.verification.facade

import org.springframework.stereotype.Component
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.dto.response.VerificationCountResponse
import proov.domain.verification.service.VerificationService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Component
class VerificationFacade(
    private val userService: UserService,
    private val promiseService: PromiseService,
    private val groupService: GroupService,
    private val verificationService: VerificationService,
) {
    // 회원과 공약 조회 권한을 확인하고 인증 수만 반환한다. 삭제 화면에 한정된 판단은 하지 않는다.
    fun getVerificationCount(
        userId: String,
        promiseId: String,
    ): VerificationCountResponse {
        userService.getById(userId)
        val groupId = promiseService.getPromiseGroupId(promiseId)

        // 모임 외부 접근과 없는 공약은 같은 오류로 응답해 인증 수를 노출하지 않는다.
        if (!groupService.isGroupMember(userId, groupId)) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }

        return VerificationCountResponse.of(verificationService.countByPromiseId(promiseId))
    }
}
