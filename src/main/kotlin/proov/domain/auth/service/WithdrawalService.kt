package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.WithdrawalResult
import proov.domain.auth.dto.command.WithdrawalCommand
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.user.enums.SocialProvider
import proov.domain.user.service.UserService
import java.time.Instant

// 회원 삭제, 모든 세션 폐기, 탈퇴 이유 저장과 소셜 연결 해제 작업 저장을 한 트랜잭션으로 커밋한다.
// 외부 제공자 호출은 여기서 하지 않는다. AuthFacade가 커밋 뒤에 시도하므로 제공자 장애가 탈퇴를 되돌리지 않는다.
// 회원 정보는 회원 도메인의 UserService를 통해 다룬다. AuthService가 UserService를 호출하는 것과 같은 방식이다.
// TODO: 모임 참여 정리와 모임장이 소유한 모임의 종료 처리는 후속 작업에서 이 트랜잭션에 연동한다.
@Service
class WithdrawalService(
    private val userService: UserService,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val socialCredentialRepository: SocialCredentialRepository,
    private val socialUnlinkTaskRepository: SocialUnlinkTaskRepository,
) {
    @Transactional
    fun withdraw(
        userId: String,
        command: WithdrawalCommand,
        withdrawnAt: Instant,
    ): WithdrawalResult {
        // 회원 한 행을 잠근다. 토큰 재발급과 로그아웃도 같은 행을 먼저 잠그므로 아래 세션 폐기와 새 토큰 발급이 엇갈리지 않는다.
        // 동시에 들어온 두 번째 탈퇴 요청은 여기서 기다린 뒤 삭제된 회원을 찾지 못해 401로 끝난다. 잠금은 커밋할 때 풀린다.
        val user = userService.getByIdForUpdate(userId)
        val socialId = requireNotNull(user.socialId) { "가입한 회원에게는 소셜 계정 ID가 있어야 합니다." }

        // 회원 행의 소셜 계정 ID는 삭제와 함께 지우므로, 그 전에 해제에 필요한 값을 작업으로 옮겨 저장한다.
        val socialCredentials = socialCredentialRepository.findByUserId(userId)
        val unlinkCredentials: List<AppleCredential?> = when (user.socialProvider) {
            // 로그인한 앱(Client ID)마다 받은 재발급 토큰을 각각 폐기한다. 저장한 토큰이 없으면 수동 확인 작업 하나를 남긴다.
            SocialProvider.APPLE -> socialCredentials.map { it.toAppleCredential() }.ifEmpty { listOf(null) }

            // Kakao는 저장한 토큰 없이 Admin Key와 회원번호로 연결을 끊는다.
            SocialProvider.KAKAO -> listOf(null)

            // Google은 ID 토큰만 받아 서버가 해제할 연결이 없다.
            SocialProvider.GOOGLE -> emptyList()
        }
        val unlinkTasks = socialUnlinkTaskRepository.saveAll(
            unlinkCredentials.map { SocialUnlinkTask.create(user.socialProvider, socialId, it, withdrawnAt) },
        )
        socialCredentialRepository.deleteAll(socialCredentials)

        // 모든 기기의 세션을 폐기한다. 이미 발급한 Access Token도 다음 요청의 세션 확인에서 거절된다.
        refreshTokenRepository.revokeAllByUserId(userId, withdrawnAt)

        // 탈퇴 이유를 남기고 회원을 삭제한다. 소셜 계정 ID와 닉네임 정보도 이때 지운다.
        userService.withdraw(user, command.reason, command.detail)

        return WithdrawalResult.from(unlinkTasks)
    }
}
