package proov.domain.verification.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.service.UserService
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.response.VerificationCountResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.service.VerificationService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Component
class VerificationFacade(
    private val userService: UserService,
    private val promiseService: PromiseService,
    private val groupService: GroupService,
    private val verificationService: VerificationService,
    private val photoAttachmentService: PhotoAttachmentService,
    private val clock: Clock,
) {
    // 회원 확인부터 인증 저장과 온보딩 완료까지 한 트랜잭션으로 묶고, 모임과 공약 행 잠금도 이 경계가 끝날 때 해제한다.
    @Transactional
    fun createVerification(
        userId: String,
        command: CreateVerificationCommand,
    ): VerificationCreatedResponse {
        // 잠금을 기다리는 사이 자정이 지나도 요청에 진입한 시각의 날짜로 공약 기간을 판정한다.
        val verifiedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val user = userService.getById(userId)
        val verifiedOn = verifiedAt.atZone(user.timeZone ?: DEFAULT_TIME_ZONE).toLocalDate()

        // 작성자 확인 후 모임 한 행을 잠근다. 종료와 참여 변경이 인증 저장과 겹치지 않게 하고 현재 참여를 다시 확인한다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, command.promiseId)
        val group = groupService.getOngoingGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, group.id)

        // 공약 수정과 삭제, 응원과 같은 모임 다음 공약 순서로 잠근다. 기간과 인증 방식은 잠근 뒤의 값으로 검증한다.
        val promise = promiseService.getPromiseForUpdate(command.promiseId)

        // 공약 잠금을 쥔 채 이번 등록 직전의 누적 인증 수와 오늘 인증 수를 읽는다. 같은 공약의 동시 등록은 이 잠금에서 차례를 기다려 완료 화면의 값이 서로 어긋나지 않는다.
        val previousCounts = verificationService.getVerificationCounts(promise.id, verifiedOn)
        val verification = verificationService.createVerification(command, promise, verifiedAt, verifiedOn)

        // 사진 행은 모임과 공약 다음에 잠근다. 업로드를 마치지 않았거나 이미 다른 곳에 쓴 사진이면 예외로 끝나 인증 저장도 함께 롤백된다.
        val photoId = command.photoId
        if (photoId != null) {
            photoAttachmentService.attach(userId, photoId, PhotoTargetType.VERIFICATION, verification.id)
        }

        // 첫 인증이면 모임, 공약, 인증까지 온보딩을 모두 마친 회원으로 남긴다. 이미 마친 회원은 회원 행을 다시 쓰지 않는다.
        if (!user.onboardingCompleted) {
            userService.completeOnboarding(userId)
        }

        return VerificationCreatedResponse.from(verification, verifiedOn, group.id, promise, previousCounts)
    }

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

    companion object {
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
