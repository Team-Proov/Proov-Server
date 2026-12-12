package proov.domain.promise.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import java.time.Clock
import java.time.LocalDate

// 회원 확인, 모임 조회와 공약 저장을 연결하고 마지막에 응답을 만든다.
@Component
class PromiseFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val clock: Clock,
) {
    // 모임 상태와 참여를 확인한 후 저장한다. 하위 쓰기 서비스는 REQUIRED로 같은 트랜잭션에 참여한다.
    @Transactional
    fun createPromise(
        userId: String,
        command: CreatePromiseCommand,
    ): PromiseSavedResponse {
        val today = LocalDate.now(clock)
        userService.getById(userId)
        val group = groupService.getOngoingByIdForUpdate(command.groupId)
        val groupMemberId = groupService.getMemberId(userId, group.id)
        val promise = promiseService.create(command, groupMemberId, today)

        return PromiseSavedResponse.from(promise, group)
    }

    // 소유자 확인 후 모임과 공약 순서로 잠가 종료 및 동시 수정과 충돌하지 않도록 한다.
    @Transactional
    fun updatePromise(
        userId: String,
        command: UpdatePromiseCommand,
    ): PromiseSavedResponse {
        val today = LocalDate.now(clock)
        userService.getById(userId)
        val groupId = promiseService.getGroupIdForOwner(userId, command.promiseId)
        val group = groupService.getOngoingByIdForUpdate(groupId)
        groupService.getMemberId(userId, group.id)
        val promise = promiseService.update(command, today)

        return PromiseSavedResponse.from(promise, group)
    }

    // 종료된 모임도 현재 참여 중인 작성자는 삭제할 수 있다. 모임 잠금은 공약 삭제가 끝날 때 해제된다.
    @Transactional
    fun deletePromise(
        userId: String,
        promiseId: String,
    ) {
        userService.getById(userId)
        val groupId = promiseService.getGroupIdForOwner(userId, promiseId)
        groupService.getByIdForUpdate(groupId)
        groupService.getMemberId(userId, groupId)
        promiseService.delete(promiseId)
    }
}
