package proov.domain.group.facade

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.service.GroupService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Component
class GroupFacade(
    private val groupService: GroupService,

    private val inviteCodeGenerator: InviteCodeGenerator,
) {
    fun create(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        repeat(MAX_CODE_GENERATION_ATTEMPTS) { attempt ->
            try {
                return groupService.create(
                    userId,
                    command,
                    inviteCodeGenerator.generate(),
                )
            } catch (exception: DataIntegrityViolationException) {
                // 실패한 PostgreSQL 트랜잭션을 재사용하지 않고 코드 유니크 충돌일 때만 새 트랜잭션에서 시도한다.
                val constraint = generateSequence<Throwable>(exception) { it.cause }
                    .filterIsInstance<ConstraintViolationException>()
                    .firstOrNull()?.constraintName
                if (constraint != INVITE_CODE_CONSTRAINT) {
                    throw exception
                }
                if (attempt == MAX_CODE_GENERATION_ATTEMPTS - 1) {
                    throw CustomException(
                        ErrorCode.GROUP_CREATION_UNAVAILABLE,
                        cause = exception,
                    )
                }
            }
        }

        error("초대 코드 생성 재시도 범위를 벗어났습니다.")
    }

    companion object {
        private const val MAX_CODE_GENERATION_ATTEMPTS = 3
        private const val INVITE_CODE_CONSTRAINT = "uk_groups_invite_code"
    }
}
