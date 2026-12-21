package proov.domain.auth.service

import io.hypersistence.tsid.TSID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.user.repository.UserRepository
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.auth.jwt.dto.TokenDto
import proov.global.config.AuthProperties
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class RefreshTokenService(
    private val userRepository: UserRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val properties: AuthProperties,
    private val clock: Clock,
    private val accessTokenGenerator: AccessTokenGenerator,
) {

    @Transactional
    fun refresh(
        refreshTokenValue: String,
        requestReceivedAt: Instant,
    ): TokenRefreshResult {
        val refreshToken = lockRefreshToken(refreshTokenValue) ?: return TokenRefreshResult.InvalidToken
        val checkedAt = clock.instant()

        // 잠금을 얻은 시점에 이미 종료된 세션이면 중복 요청 판정보다 먼저 거절한다.
        if (refreshToken.revokedAt != null || checkedAt >= refreshToken.expiresAt) {
            return TokenRefreshResult.InvalidToken
        }

        // 잠금 대기 시간 때문에 동시에 도착한 요청을 재사용으로 잘못 판정하지 않도록 수신 시각을 비교한다.
        val usedAt = refreshToken.usedAt
        if (usedAt != null && requestReceivedAt < usedAt.plus(properties.refreshReuseGrace)) {
            return TokenRefreshResult.DuplicateRequest
        }

        // 유예 시간이 지난 뒤 이미 사용한 토큰이 다시 들어오면 같은 세션 전체를 폐기한다.
        if (usedAt != null) {
            refreshTokenRepository.revokeSession(
                sessionId = refreshToken.sessionId,
                userId = refreshToken.userId,
                revokedAt = checkedAt,
            )

            return TokenRefreshResult.ReuseDetected
        }

        // 1분도 남지 않은 세션에는 토큰을 새로 발급하지 않는다.
        if (checkedAt.plus(AuthProperties.MIN_SESSION_REMAINING) > refreshToken.expiresAt) {
            return TokenRefreshResult.InvalidToken
        }

        refreshToken.consume(checkedAt)
        val newTokens = issueTokensForSession(
            userId = refreshToken.userId,
            sessionId = refreshToken.sessionId,
            sessionExpiresAt = refreshToken.expiresAt,
        )

        return TokenRefreshResult.Issued(newTokens)
    }

    @Transactional
    fun logout(
        refreshTokenValue: String,
    ) {
        val refreshToken = lockRefreshToken(refreshTokenValue) ?: return

        // 앱이 재발급 응답을 놓쳐 이전 토큰을 보내더라도 같은 세션에서 발급한 토큰을 모두 폐기한다.
        refreshTokenRepository.revokeSession(
            sessionId = refreshToken.sessionId,
            userId = refreshToken.userId,
            revokedAt = clock.instant(),
        )
    }

    // MANDATORY는 AuthService.login 또는 UserService.signUp의 트랜잭션에 참여한다. 기존 트랜잭션이 없으면 즉시 실패한다.
    // 회원 상태와 첫 Refresh Token 행을 함께 커밋하거나 롤백해야 회원과 토큰이 일치한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun issueTokens(
        userId: String,
    ): TokenResponse {
        val sessionId = TSID.Factory.getTsid().toString()

        // 재발급에도 최초 만료 시각을 유지하므로 PostgreSQL이 저장하는 정밀도로 한 번만 정한다.
        val sessionExpiresAt = clock.instant().plus(properties.refreshTokenTtl).truncatedTo(ChronoUnit.MICROS)

        return issueTokensForSession(
            userId = userId,
            sessionId = sessionId,
            sessionExpiresAt = sessionExpiresAt,
        )
    }

    private fun lockRefreshToken(
        refreshTokenValue: String,
    ): RefreshToken? {
        // 잠금 전에는 회원 ID만 읽어 JPA가 이전 상태의 토큰 엔티티를 캐시에 보관하지 않게 한다.
        val tokenHash = RandomTokenGenerator.hash(refreshTokenValue)
        val userId = refreshTokenRepository.findUserIdByTokenHash(tokenHash) ?: return null

        // 회원 행을 먼저 잠가 같은 회원의 재발급과 로그아웃을 직렬화한 뒤 최신 토큰 행을 잠근다.
        userRepository.findByIdForUpdate(userId) ?: return null

        return refreshTokenRepository.findByTokenHashForUpdate(tokenHash)
    }

    private fun issueTokensForSession(
        userId: String,
        sessionId: String,
        sessionExpiresAt: Instant,
    ): TokenResponse {
        // Refresh Token 원문은 앱에 전달하고 DB에는 비교용 해시만 저장한다.
        val refreshTokenValue = RandomTokenGenerator.generate()
        val storedToken = RefreshToken.create(
            userId = userId,
            sessionId = sessionId,
            tokenHash = RandomTokenGenerator.hash(refreshTokenValue),
            expiresAt = sessionExpiresAt,
        )
        refreshTokenRepository.save(storedToken)

        // Access JWT에도 같은 세션 ID를 넣어 보호 요청이 이 로그인 상태를 확인할 수 있게 한다.
        val accessToken = accessTokenGenerator.generate(
            userId = userId,
            sessionId = sessionId,
            sessionExpiresAt = sessionExpiresAt,
        )
        val refreshToken = TokenDto.of(
            value = refreshTokenValue,
            expiresAt = sessionExpiresAt,
        )

        return TokenResponse.from(accessToken, refreshToken)
    }

    // 탈퇴하는 회원의 모든 기기 세션을 폐기한다. 이미 발급한 Access Token도 다음 요청의 세션 확인에서 거절된다. 회원탈퇴의 트랜잭션에 참여한다.
    @Transactional
    fun revokeAllSessions(
        userId: String,
        revokedAt: Instant,
    ) {
        refreshTokenRepository.revokeAllByUserId(userId, revokedAt)
    }
}
