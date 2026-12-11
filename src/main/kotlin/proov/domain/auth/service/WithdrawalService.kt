package proov.domain.auth.service

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.WithdrawalResult
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.user.enums.SocialProvider
import proov.domain.user.enums.WithdrawalReason
import proov.domain.user.event.UserWithdrawn
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 회원은 soft delete하고 세션 폐기와 외부 연결 해제 작업 저장까지 하나의 트랜잭션으로 커밋한다.
@Service
class WithdrawalService(
    private val userRepository: UserRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val socialCredentialRepository: SocialCredentialRepository,
    private val unlinkTaskRepository: SocialUnlinkTaskRepository,
    private val accountLockService: SocialAccountLockService,
    private val userService: UserService,
    private val clock: Clock,
    private val applicationEventPublisher: ApplicationEventPublisher,
) {
    @Transactional
    fun withdraw(
        userId: String,
        reason: WithdrawalReason,
        detail: String?,
    ): WithdrawalResult {
        accountLockService.lockByUserId(userId)
        val user = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
        val credentials = socialCredentialRepository.findByUserId(userId)
        val now = clock.instant()
        // Apple 자격증명 도입 전 회원도 수동 확인 기록을 남겨 같은 소셜 계정의 재가입을 막는다.
        val unlinkCredentials: List<AppleCredential?> = when (user.socialProvider) {
            SocialProvider.APPLE -> credentials.map { it.toAppleCredential() }.ifEmpty { listOf(null) }
            SocialProvider.KAKAO -> listOf(null)
            SocialProvider.GOOGLE -> emptyList()
        }
        val unlinkTasks = unlinkTaskRepository.saveAll(
            unlinkCredentials.map { credential ->
                SocialUnlinkTask.create(
                    user.socialProvider,
                    requireNotNull(user.socialId),
                    credential,
                    now,
                )
            },
        )
        socialCredentialRepository.deleteAll(credentials)
        // 탈퇴와 모든 세션 폐기를 원자적으로 반영해 이전 토큰의 접근을 막는다.
        refreshTokenRepository.revokeAllByUserId(userId, now)
        // 같은 트랜잭션에서 모임 참여 정리를 마쳐야 회원 탈퇴와 함께 커밋할 수 있다.
        applicationEventPublisher.publishEvent(UserWithdrawn(userId))
        userService.withdraw(user, reason, detail)

        return WithdrawalResult(
            unlinkTasks.map { it.id },
            unlinkTasks.any { it.status == UnlinkTaskStatus.MANUAL_REQUIRED },
        )
    }
}
