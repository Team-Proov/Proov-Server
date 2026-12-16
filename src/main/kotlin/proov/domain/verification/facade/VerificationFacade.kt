package proov.domain.verification.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.service.UserService
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.domain.verification.dto.command.GetVerificationsCommand
import proov.domain.verification.dto.response.MyVerificationPageResponse
import proov.domain.verification.dto.response.VerificationCountResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.dto.response.VerificationPageResponse
import proov.domain.verification.service.VerificationService
import proov.global.common.time.TimeZones
import java.time.Clock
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
        val recordedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val user = userService.getById(userId)
        val verificationDate = recordedAt.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        // 작성자 확인 후 모임 한 행을 잠근다. 종료와 참여 변경이 인증 저장과 겹치지 않게 하고 현재 참여를 다시 확인한다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, command.promiseId)
        val group = groupService.getOngoingGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, group.id)

        // 공약 수정과 삭제, 응원과 같은 모임 다음 공약 순서로 잠근다. 기간과 인증 방식은 잠근 뒤의 값으로 검증한다.
        val promise = promiseService.getPromiseForUpdate(command.promiseId)
        val previousCounts = verificationService.getVerificationCounts(promise.id, verificationDate)
        val verification = verificationService.createVerification(command, promise, recordedAt, verificationDate)

        // 사진 행은 모임과 공약 다음에 잠근다. 업로드를 마치지 않았거나 이미 다른 곳에 쓴 사진이면 예외로 끝나 인증 저장도 함께 롤백된다.
        val photoId = command.photoId
        if (photoId != null) {
            photoAttachmentService.attach(userId, photoId, PhotoTargetType.VERIFICATION, verification.id)
        }

        // 첫 인증이면 모임, 공약, 인증까지 온보딩을 모두 마친 회원으로 남긴다. 이미 마친 회원은 회원 행을 다시 쓰지 않는다.
        if (!user.onboardingCompleted) {
            userService.completeOnboarding(userId)
        }

        return VerificationCreatedResponse.from(verification, group.id, promise, previousCounts)
    }

    @Transactional(readOnly = true)
    fun getPromiseVerifications(
        userId: String,
        promiseId: String,
        command: GetVerificationsCommand,
    ): VerificationPageResponse {
        userService.getById(userId)
        promiseService.validatePromiseViewer(userId, promiseId)

        val page = verificationService.getPromiseVerifications(promiseId, command)
        val photos = photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, page.items.map { it.verificationId })

        return VerificationPageResponse.from(page, photos)
    }

    @Transactional(readOnly = true)
    fun getMyVerifications(
        userId: String,
        command: GetMyVerificationsCommand,
    ): MyVerificationPageResponse {
        // 공약 요약과 인증 페이지를 조립하는 읽기 경계다. 행 잠금을 요청하지 않으며 서비스에 중복 트랜잭션을 열지 않는다.
        userService.getById(userId)

        val page = verificationService.getMyVerifications(userId, command)
        val verificationIds = page.items.flatMap { it.records.items }.map { it.verificationId }
        val photos = photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, verificationIds)

        return MyVerificationPageResponse.from(page, photos)
    }

    @Transactional(readOnly = true)
    fun getVerificationDetail(
        userId: String,
        verificationId: String,
    ): VerificationDetailResponse {
        userService.getById(userId)

        val detail = verificationService.getVerificationDetail(userId, verificationId)
        val photos = photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, listOf(verificationId))

        return VerificationDetailResponse.from(detail, userId, photos[verificationId]?.firstOrNull())
    }

    fun getVerificationCount(
        userId: String,
        promiseId: String,
    ): VerificationCountResponse {
        userService.getById(userId)
        promiseService.validatePromiseViewer(userId, promiseId)

        return VerificationCountResponse.of(verificationService.countByPromiseId(promiseId))
    }
}
