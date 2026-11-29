package proov.domain.auth.service

import io.hypersistence.tsid.TSID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.RefreshResult
import proov.domain.auth.dto.SignupIdentity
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

@Service
class AuthService(
    private val userRepository: UserRepository,
    private val accessTokenGenerator: AccessTokenGenerator,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val userService: UserService,
    private val properties: AuthProperties,
    private val clock: Clock,
) {
    @Transactional
    fun login(
        identity: SignupIdentity,
    ): TokenResponse? {
        // 탈퇴와 발급이 엇갈리지 않도록 모든 계정 변경은 회원 잠금을 먼저 잡는다.
        val user = userRepository.findBySocialAccountForUpdate(identity.provider, identity.socialId) ?: return null
        return issueTokens(user.id, TSID.Factory.getTsid().toString())
    }

    @Transactional
    fun signup(
        identity: SignupIdentity,
        nickname: Nickname,
        signupTokenHash: String,
    ): TokenResponse {
        // 회원 생성과 첫 세션을 함께 커밋해 반쪽 가입을 막는다.
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname, signupTokenHash)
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
    ) {
        val user = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
        // 탈퇴와 모든 세션 폐기를 원자적으로 반영해 이전 토큰의 접근을 막는다.
        refreshTokenRepository.revokeAllByUserId(userId, clock.instant())
        userService.withdraw(user, reason, detail)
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
