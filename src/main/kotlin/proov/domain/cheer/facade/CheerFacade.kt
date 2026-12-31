package proov.domain.cheer.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.cheer.dto.command.SendPromiseCheerCommand
import proov.domain.cheer.dto.command.SendVerificationCheerCommand
import proov.domain.cheer.dto.response.CheerSentResponse
import proov.domain.cheer.dto.response.ReceivedCheerListResponse
import proov.domain.cheer.service.CheerService
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService
import proov.global.common.time.TimeZones
import java.time.Clock
import java.time.temporal.ChronoUnit

// TODO: 회원 탈퇴 시 기존 응원 처리 정책은 탈퇴 API 구현에서 연결한다.
@Component
class CheerFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val verificationService: VerificationService,
    private val cheerService: CheerService,
    private val clock: Clock,
) {
    // 친구의 공약에 직접 응원한다. 모임 행을 공유 잠금해 저장이 끝날 때까지 공약 삭제, 모임 나가기와 종료를 기다리게 한다.
    // 공유 잠금이라 응원끼리는 서로 기다리지 않는다. 중복 전송은 DB 유니크 제약이 막는다.
    @Transactional
    fun sendPromiseCheer(
        senderUserId: String,
        command: SendPromiseCheerCommand,
    ): CheerSentResponse {
        // 잠금을 기다리다 자정이 지나도 요청이 들어온 날짜로 하루 한 번을 판정하도록 시각을 먼저 정한다.
        val sentAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val sender = userService.getById(senderUserId)

        // 모임 밖 회원은 잠그기 전에 거절한다. 공약이 있는지 알 수 없게 없는 공약과 같은 404로 응답한다.
        val groupId = promiseService.getGroupIdForPromiseViewer(senderUserId, command.promiseId)
        groupService.getOngoingGroupForShare(groupId)
        val promise = promiseService.getPromise(command.promiseId)
        groupService.validateCheer(senderUserId, groupId, promise.groupMemberId)

        val senderTimeZone = sender.timeZone ?: TimeZones.DEFAULT_USER_ZONE
        val cheer = cheerService.sendPromiseCheer(senderUserId, promise.id, command.cheerType, sentAt, senderTimeZone)

        return CheerSentResponse.from(cheer)
    }

    // 친구의 인증 한 건에 응원한다. 공약은 요청으로 받지 않고 인증에서 찾는다. 잠금은 sendPromiseCheer와 같다.
    @Transactional
    fun sendVerificationCheer(
        senderUserId: String,
        command: SendVerificationCheerCommand,
    ): CheerSentResponse {
        val sentAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(senderUserId)

        // 볼 수 없는 인증은 잠그기 전에 없는 인증과 같은 404로 거절한다.
        val promiseId = verificationService.getPromiseIdForViewer(senderUserId, command.verificationId)
        val groupId = promiseService.getGroupIdForPromiseViewer(senderUserId, promiseId)
        groupService.getOngoingGroupForShare(groupId)
        val promise = promiseService.getPromise(promiseId)
        groupService.validateCheer(senderUserId, groupId, promise.groupMemberId)

        val verification = verificationService.getVerification(command.verificationId, promise.id)
        val cheer = cheerService.sendVerificationCheer(senderUserId, verification, command.cheerType, sentAt)

        return CheerSentResponse.from(cheer)
    }

    @Transactional(readOnly = true)
    fun getPromiseReceivedCheers(
        viewerUserId: String,
        promiseId: String,
    ): ReceivedCheerListResponse {
        userService.getById(viewerUserId)

        // 회원 확인 후 모임 참여 조건과 유형별 응원 수를 같은 쿼리로 조회한다.
        val summaries = cheerService.getPromiseReceivedCheers(viewerUserId, promiseId)

        return ReceivedCheerListResponse.from(summaries)
    }
}
