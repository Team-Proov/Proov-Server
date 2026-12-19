package proov.domain.verification.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.cheer.service.CheerService
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.service.UserService
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.domain.verification.dto.command.GetPromiseVerificationsCommand
import proov.domain.verification.dto.response.MyVerificationListResponse
import proov.domain.verification.dto.response.PromiseVerificationListResponse
import proov.domain.verification.dto.response.VerificationCountResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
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
    private val cheerService: CheerService,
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
        val verification = verificationService.createVerification(command, promise, recordedAt, verificationDate)

        // 사진 행은 모임과 공약 다음에 잠근다. 업로드를 마치지 않았거나 이미 다른 곳에 쓴 사진이면 예외로 끝나 인증 저장도 함께 롤백된다.
        val photoId = command.photoId
        if (photoId != null) {
            photoAttachmentService.attach(userId, photoId, PhotoTargetType.VERIFICATION, verification.id)
        }
        // 검증을 통과한 인증을 저장한 다음 집계한다. 같은 트랜잭션의 조회가 INSERT를 먼저 반영해 방금 남긴 인증도 포함한다.
        val verificationCounts = verificationService.getVerificationCounts(promise.id, verificationDate)

        // 첫 인증이면 모임, 공약, 인증까지 온보딩을 모두 마친 회원으로 남긴다. 이미 마친 회원은 회원 행을 다시 쓰지 않는다.
        if (!user.onboardingCompleted) {
            userService.completeOnboarding(userId)
        }

        return VerificationCreatedResponse.from(verification, group.id, promise, verificationCounts)
    }

    // 공약 인증 내역 조회다. 회원과 조회 권한을 확인한 뒤 한 페이지를 읽는다. 읽기만 하므로 행을 잠그지 않는다.
    @Transactional(readOnly = true)
    fun getPromiseVerifications(
        userId: String,
        command: GetPromiseVerificationsCommand,
    ): PromiseVerificationListResponse {
        userService.getById(userId)

        // 같은 모임의 현재 참여자만 볼 수 있다. 없는 공약과 모임 밖 회원은 같은 404로 응답한다.
        promiseService.validatePromiseViewer(userId, command.promiseId)

        // 이 페이지 인증의 사진과 응원 전송 여부를 각각 한 번에 읽는다. 인증 수가 늘어도 조회 횟수는 같다.
        val verificationPage = verificationService.getPromiseVerifications(command)
        val verificationIds = verificationPage.items.map { it.verificationId }
        val photos = getVerificationPhotos(verificationIds)
        val cheeredVerificationIds = cheerService.getCheeredVerificationIds(userId, verificationIds)

        return PromiseVerificationListResponse.from(verificationPage, photos, cheeredVerificationIds)
    }

    // 나의 인증 기록 조회다. 공약 묶음의 머리 정보와 공약별 최신 인증을 한 번씩 읽어 조립한다.
    // 읽기 경계는 여기 하나이고 행을 잠그지 않는다.
    @Transactional(readOnly = true)
    fun getMyVerifications(
        userId: String,
        command: GetMyVerificationsCommand,
    ): MyVerificationListResponse {
        userService.getById(userId)

        // 공약 수가 늘어도 조회는 요약 한 번과 인증 한 번이다.
        val summaryPage = verificationService.getMyPromiseSummaries(userId, command)
        val promiseIds = summaryPage.items.map { it.promiseId }
        val verificationPages = verificationService.getLatestVerificationPages(promiseIds, command.recordSize)

        // 화면에 내보낼 인증(공약마다 recordSize건)의 사진을 한 번에 읽는다.
        val shownVerificationIds = verificationPages.values.flatMap { it.items }.map { it.verificationId }
        val photos = getVerificationPhotos(shownVerificationIds)

        return MyVerificationListResponse.from(summaryPage, verificationPages, photos)
    }

    // 인증 한 건의 상세다. 같은 모임의 현재 참여자만 볼 수 있고, 없는 인증과 모임 밖 회원은 같은 404로 응답한다.
    @Transactional(readOnly = true)
    fun getVerificationDetail(
        userId: String,
        verificationId: String,
    ): VerificationDetailResponse {
        userService.getById(userId)
        val detail = verificationService.getVerificationDetail(userId, verificationId)
        val photos = getVerificationPhotos(listOf(verificationId))

        // 친구 인증의 응원 버튼 상태를 복원한다. 인증 응원은 한 번뿐이라 날짜를 보지 않는다.
        val cheered = verificationId in cheerService.getCheeredVerificationIds(userId, listOf(verificationId))

        return VerificationDetailResponse.from(detail, userId, photos[verificationId]?.firstOrNull(), cheered)
    }

    fun getVerificationCount(
        userId: String,
        promiseId: String,
    ): VerificationCountResponse {
        userService.getById(userId)
        promiseService.validatePromiseViewer(userId, promiseId)

        return VerificationCountResponse.of(verificationService.countByPromiseId(promiseId))
    }

    // 인증 ID별 사진이다. 사진이 없는 인증은 결과에 없다.
    private fun getVerificationPhotos(
        verificationIds: List<String>,
    ): Map<String, List<PhotoResponse>> {
        return photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, verificationIds)
    }
}
