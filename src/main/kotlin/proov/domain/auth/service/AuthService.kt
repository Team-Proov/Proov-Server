package proov.domain.auth.service

import io.hypersistence.tsid.TSID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.RefreshResult
import proov.domain.auth.dto.SignupIdentity
import proov.domain.auth.dto.WithdrawalResult
import proov.domain.auth.entity.SocialCredential
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.user.enums.SocialProvider
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.auth.token.OpaqueTokens
import proov.domain.user.enums.WithdrawalReason
import proov.domain.user.model.Nickname
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.auth.jwt.dto.TokenDto
import proov.global.config.AuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 검증된 소셜 신원으로 회원과 세션을 처리한다. 외부 호출은 Facade에서 끝내고 여기서 DB 트랜잭션을 연다.
@Service
class AuthService(
    private val userRepository: UserRepository,
    private val accessTokenGenerator: AccessTokenGenerator,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val userService: UserService,
    private val properties: AuthProperties,
    private val clock: Clock,
    private val socialCredentialRepository: SocialCredentialRepository,
    private val unlinkTaskRepository: SocialUnlinkTaskRepository,
    private val accountLockService: SocialAccountLockService,
) {
    @Transactional
    fun login(
        identity: SignupIdentity,
    ): TokenResponse? {
        accountLockService.lock(identity.provider, identity.socialId)
        assertNoPendingWithdrawal(identity)
        // 소셜 계정 잠금 다음에 회원 행을 잠가 탈퇴와 발급 순서를 일치시킨다.
        val user = userRepository.findBySocialAccountForUpdate(identity.provider, identity.socialId) ?: return null
        saveCredential(user.id, identity)
        return issueTokens(user.id, TSID.Factory.getTsid().toString())
    }

    @Transactional
    fun signup(
        identity: SignupIdentity,
        nickname: Nickname,
        signupTokenHash: String,
    ): TokenResponse {
        accountLockService.lock(identity.provider, identity.socialId)
        assertNoPendingWithdrawal(identity)
        // 회원 생성과 첫 세션을 함께 커밋해 반쪽 가입을 막는다.
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname, signupTokenHash)
        saveCredential(registeredUser.id, identity)
        return issueTokens(registeredUser.id, TSID.Factory.getTsid().toString())
    }

    @Transactional
    fun refresh(
        refreshTokenValue: String,
    ): RefreshResult {
        val tokenHash = OpaqueTokens.hash(refreshTokenValue)
        val userId = refreshTokenRepository.findUserIdByTokenHash(tokenHash) ?: return RefreshResult.Invalid
        // 일관된 잠금 순서로 탈퇴·로그아웃과의 경쟁 및 중복 회전을 막는다.
        userRepository.findByIdForUpdate(userId) ?: return RefreshResult.Invalid
        val refreshToken = refreshTokenRepository.findByTokenHashForUpdate(tokenHash) ?: return RefreshResult.Invalid
        val now = clock.instant()
        if (refreshToken.revokedAt != null || !now.isBefore(refreshToken.expiresAt)) return RefreshResult.Invalid

        // 짧은 네트워크 중복과 탈취 의심 재사용을 구분하고 폐기 결과를 먼저 커밋한다.
        val usedAt = refreshToken.usedAt
        if (usedAt != null) {
            if (now.isBefore(usedAt.plus(properties.refreshReuseGrace))) return RefreshResult.Race
            refreshTokenRepository.revokeFamily(refreshToken.familyId, userId, now)
            return RefreshResult.Reused
        }
        refreshToken.consume(now)
        return RefreshResult.Issued(issueTokens(userId, refreshToken.familyId))
    }

    @Transactional
    fun logout(
        userId: String,
        sessionId: String,
    ) {
        // 다른 기기는 유지하고 요청한 로그인 세션만 폐기한다.
        userRepository.findByIdForUpdate(userId) ?: return
        refreshTokenRepository.revokeFamily(sessionId, userId, clock.instant())
    }

    @Transactional
    fun withdraw(
        userId: String,
        reason: WithdrawalReason,
        detail: String?,
    ): WithdrawalResult {
        accountLockService.lockByUserId(userId)
        val user = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
        val credentials = socialCredentialRepository.findByUserId(userId)
        // 네이티브 App ID와 웹 Services ID의 토큰을 모두 해제한다. 한쪽을 덮어쓰지 않는다.
        val unlinkTasks = when (user.socialProvider) {
            SocialProvider.KAKAO -> listOf(SocialUnlinkTask.create(user.socialProvider, requireNotNull(user.socialId), null, clock.instant()))
            SocialProvider.APPLE -> credentials.map {
                SocialUnlinkTask.create(user.socialProvider, requireNotNull(user.socialId), it.toAppleCredential(), clock.instant())
            }
            SocialProvider.GOOGLE -> emptyList()
        }
        unlinkTaskRepository.saveAll(unlinkTasks)
        socialCredentialRepository.deleteAll(credentials)
        // 탈퇴와 모든 세션 폐기를 원자적으로 반영해 이전 토큰의 접근을 막는다.
        refreshTokenRepository.revokeAllByUserId(userId, clock.instant())
        userService.withdraw(user, reason, detail)
        return WithdrawalResult(unlinkTasks.map { it.id }, user.socialProvider == SocialProvider.APPLE && credentials.isEmpty())
    }

    private fun assertNoPendingWithdrawal(
        identity: SignupIdentity,
    ) {
        // 외부 해제가 새로 가입한 계정의 연결까지 끊지 않도록 완료 전 재가입을 막는다.
        if (unlinkTaskRepository.existsByProviderAndSocialId(identity.provider, identity.socialId)) {
            throw CustomException(ErrorCode.WITHDRAWAL_PENDING)
        }
    }

    private fun saveCredential(
        userId: String,
        identity: SignupIdentity,
    ) {
        identity.appleCredential?.let { credential ->
            val existing = socialCredentialRepository.findByUserIdAndClientId(userId, credential.clientId)
            if (existing == null) socialCredentialRepository.save(SocialCredential.create(userId, credential))
            else existing.replaceToken(credential)
        }
    }

    private fun issueTokens(
        userId: String,
        familyId: String,
    ): TokenResponse {
        val refreshTokenValue = OpaqueTokens.generate()
        val refreshTokenExpiresAt = clock.instant().plus(properties.refreshTokenTtl)
        refreshTokenRepository.save(RefreshToken.create(userId, familyId, OpaqueTokens.hash(refreshTokenValue), refreshTokenExpiresAt))
        val accessToken = accessTokenGenerator.generate(userId, familyId)
        val refreshToken = TokenDto.of(refreshTokenValue, refreshTokenExpiresAt)
        return TokenResponse.from(accessToken, refreshToken)
    }
}
