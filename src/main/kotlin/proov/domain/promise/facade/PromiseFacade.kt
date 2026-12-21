package proov.domain.promise.facade

import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.dto.PromiseVerificationStatistics
import proov.domain.promise.dto.response.PromiseDeletionPreviewResponse
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.dto.response.PromiseInfoResponse
import proov.domain.promise.dto.response.PromiseSummaryResponse
import proov.domain.promise.dto.response.FriendGroupPromiseListResponse
import proov.domain.promise.dto.response.MyGroupPromiseListResponse
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.global.common.time.TimeZones
import java.time.Clock

// 회원 확인, 모임 조회와 공약 저장을 연결하고 마지막에 응답을 만든다.
@Component
class PromiseFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun getFriendGroupPromises(
        userId: String,
        groupId: String,
    ): FriendGroupPromiseListResponse {
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 없는 모임과 현재 참여하지 않은 모임은 똑같이 거절한 뒤 공약을 읽는다.
        groupService.getJoinedGroup(userId, groupId)

        // 응원을 저장할 때와 같은 회원 시간대의 오늘로 버튼 상태를 조회한다.
        val timeZone = user.timeZone ?: TimeZones.DEFAULT_USER_ZONE
        val friendPromises = groupService.getFriendPromiseCards(groupId, userId, requestedAt.atZone(timeZone).toLocalDate())

        return FriendGroupPromiseListResponse.from(friendPromises)
    }

    @Transactional(readOnly = true)
    fun getMyGroupPromises(
        userId: String,
        groupId: String,
    ): MyGroupPromiseListResponse {
        userService.getById(userId)

        // 없는 모임과 현재 참여하지 않은 모임은 똑같이 거절한 뒤 공약을 읽는다.
        groupService.getJoinedGroup(userId, groupId)
        val myPromises = groupService.getMyPromiseAchievements(groupId, userId)

        return MyGroupPromiseListResponse.from(myPromises)
    }

    @Transactional
    fun createPromise(
        userId: String,
        command: CreatePromiseCommand,
    ): PromiseSavedResponse {
        // DB 조회나 잠금을 기다리는 사이 자정이 지나도 이 요청의 날짜 기준은 바꾸지 않는다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)
        val today = requestedAt.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        // 모임 한 행을 잠근 뒤 현재 참여를 확인해 종료나 참여 변경과 공약 저장이 겹치지 않게 한다.
        val group = groupService.getOngoingGroupForUpdate(command.groupId)
        val groupMemberId = groupService.getGroupMemberId(userId, group.id)

        // 하위 쓰기 서비스도 같은 트랜잭션에 참여하며, 저장된 실제 기간으로 완료 응답을 만든다.
        val promise = promiseService.createPromise(command, groupMemberId, today)

        return PromiseSavedResponse.from(promise, group)
    }

    @Transactional
    fun updatePromise(
        userId: String,
        command: UpdatePromiseCommand,
    ): PromiseSavedResponse {
        // 종료일의 과거 여부도 요청에 진입한 시각과 회원 시간대를 기준으로 한 번만 판단한다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)
        val today = requestedAt.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        // 작성자 확인 후 모임 한 행을 잠근다. 모임 잠금은 아래 공약 수정이 끝날 때까지 유지한다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, command.promiseId)
        val group = groupService.getOngoingGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, group.id)

        // 모임 다음 공약 순서로 잠가 설정과 수정 횟수를 함께 변경한다.
        val promise = promiseService.updatePromise(command, today)

        return PromiseSavedResponse.from(promise, group)
    }

    // 삭제와 같은 사람만 볼 수 있다. 조회만 하므로 행을 잠그지 않고, 실제 삭제가 잠금 아래에서 다시 판정한다.
    @Transactional(readOnly = true)
    fun getDeletionPreview(
        userId: String,
        promiseId: String,
    ): PromiseDeletionPreviewResponse {
        userService.getById(userId)

        // 모임 밖 회원과 삭제한 모임은 404, 같은 모임의 다른 참여자는 403이다.
        promiseService.validatePromiseViewer(userId, promiseId)
        promiseService.getGroupIdForPromiseAuthor(userId, promiseId)

        // 팝업에 표시할 공약 제목과 함께 사라질 인증, 응원 수를 읽는다.
        return PromiseDeletionPreviewResponse.from(promiseService.getDeletionPreview(promiseId))
    }

    @Transactional
    fun deletePromise(
        userId: String,
        promiseId: String,
    ) {
        userService.getById(userId)

        // 종료된 모임도 현재 참여 중인 작성자는 삭제할 수 있어 진행 여부는 검사하지 않는다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, promiseId)
        groupService.getGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, groupId)

        // 모임 잠금을 유지한 같은 트랜잭션에서 공약과 연결 기록을 모두 삭제한다.
        promiseService.deletePromise(promiseId)
    }

    @Transactional(readOnly = true)
    fun getPromiseSummary(
        userId: String,
        promiseId: String,
    ): PromiseSummaryResponse {
        val (promiseDetail, verificationStatistics) = getPromiseDetailWithStatistics(userId, promiseId)

        return PromiseSummaryResponse.from(promiseDetail, verificationStatistics, userId)
    }

    @Transactional(readOnly = true)
    fun getPromiseInfo(
        userId: String,
        promiseId: String,
    ): PromiseInfoResponse {
        val (promiseDetail, verificationStatistics) = getPromiseDetailWithStatistics(userId, promiseId)

        return PromiseInfoResponse.from(promiseDetail, verificationStatistics)
    }

    private fun getPromiseDetailWithStatistics(
        userId: String,
        promiseId: String,
    ): Pair<PromiseDetailProjection, PromiseVerificationStatistics> {
        // 조회하는 사이 자정이 지나도 요청에 진입한 시각으로 연속 인증의 오늘을 정한다.
        val requestedAt = clock.instant()
        userService.getById(userId)
        val promiseDetail = promiseService.getPromiseDetail(userId, promiseId)

        // 인증은 공약 작성자만 남기므로 "오늘"도 작성자의 시간대로 정한다. 같은 모임의 친구가 봐도 작성자가 보는 값과 같다.
        // 지난 인증의 날짜는 인증할 때 작성자 시간대로 저장해 둔 값을 읽어서, 같은 기준으로 날짜를 비교한다.
        val today = requestedAt.atZone(promiseDetail.authorTimeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()
        val verificationStatistics = promiseService.getVerificationStatistics(promiseId, promiseDetail.promise.dailyTargetCount, today)

        return promiseDetail to verificationStatistics
    }
}
