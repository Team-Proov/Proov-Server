package proov.domain.verification.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.dto.command.GetVerificationsCommand
import proov.domain.verification.dto.response.MyVerificationPageResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.dto.response.VerificationPageResponse
import proov.domain.verification.service.VerificationQueryService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 회원과 조회 권한 확인을 인증 기록 조회에 연결한다. 읽기 요청에는 모임이나 공약 행의 잠금을 사용하지 않는다.
@Component
class VerificationQueryFacade(
    private val userService: UserService,
    private val promiseService: PromiseService,
    private val groupService: GroupService,
    private val verificationQueryService: VerificationQueryService,
) {
    @Transactional(readOnly = true)
    fun getPromiseVerifications(
        userId: String,
        promiseId: String,
        command: GetVerificationsCommand,
    ): VerificationPageResponse {
        userService.getById(userId)
        val groupId = promiseService.getPromiseGroupId(promiseId)

        // 모임 밖 회원과 없는 공약은 같은 오류로 응답해 인증 내용을 노출하지 않는다. 종료된 모임도 현재 참여자는 기록을 볼 수 있다.
        if (!groupService.isGroupMember(userId, groupId)) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }

        return verificationQueryService.getPromiseVerifications(promiseId, command)
    }

    @Transactional(readOnly = true)
    fun getMyVerifications(
        userId: String,
        command: GetVerificationsCommand,
    ): MyVerificationPageResponse {
        userService.getById(userId)

        return verificationQueryService.getMyVerifications(userId, command)
    }

    @Transactional(readOnly = true)
    fun getVerificationDetail(
        userId: String,
        verificationId: String,
    ): VerificationDetailResponse {
        userService.getById(userId)

        // 같은 모임 참여 여부는 인증을 읽는 조회가 함께 확인한다. 종료된 모임의 인증도 현재 참여자는 볼 수 있다.
        return verificationQueryService.getVerificationDetail(userId, verificationId)
    }
}
