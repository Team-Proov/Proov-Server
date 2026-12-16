package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.dto.command.LoginStartCommand
import proov.domain.auth.dto.response.LoginStartResponse
import proov.domain.auth.entity.LoginAttempt
import proov.domain.auth.repository.LoginAttemptRepository
import proov.domain.user.enums.SocialProvider
import proov.global.config.LoginAttemptProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.temporal.ChronoUnit

// 일회용 로그인 시도의 발급, 조회, 사용 처리와 만료 행 정리를 담당한다.
// 소셜 토큰 검증은 외부 호출이라 AuthFacade가 트랜잭션 밖에서 하고, 그 앞뒤의 DB 작업만 여기서 짧은 트랜잭션으로 처리한다.
// 외부 검증에 걸린 시간만큼 만료 판정이 달라져야 하므로 각 메서드가 실행 시점의 시각을 직접 읽는다.
@Service
class LoginAttemptService(
    private val loginAttemptRepository: LoginAttemptRepository,
    private val properties: LoginAttemptProperties,
    private val clock: Clock,
) {
    @Transactional
    fun issue(
        command: LoginStartCommand,
    ): LoginStartResponse {
        // loginToken은 저장한 시도를 찾는 값이고 nonce는 소셜 ID 토큰과 이 시도를 묶는 값이라 서로 다른 난수로 만든다.
        val loginToken = RandomTokenGenerator.generate()
        val nonce = RandomTokenGenerator.generate()

        // 응답과 PostgreSQL에 저장한 만료 시각이 같도록 마이크로초 단위로 맞춘다.
        val expiresAt = clock.instant().plus(properties.ttl).truncatedTo(ChronoUnit.MICROS)

        // 원문은 응답으로 한 번만 전달하고 DB에는 비교용 해시만 남긴다.
        val loginAttempt = LoginAttempt.create(
            provider = command.provider,
            loginTokenHash = RandomTokenGenerator.hash(loginToken),
            nonceHash = RandomTokenGenerator.hash(nonce),
            expiresAt = expiresAt,
        )
        loginAttemptRepository.save(loginAttempt)

        return LoginStartResponse.of(loginToken, nonce, expiresAt)
    }

    // 사용 처리는 하지 않고 지금 쓸 수 있는 시도인지만 확인한다. 외부 검증 전과 후에 각각 호출한다.
    @Transactional(readOnly = true)
    fun getAvailableAttempt(
        provider: SocialProvider,
        loginToken: String,
    ): LoginAttempt {
        // 발급한 적 없는 토큰이거나 다른 제공자로 시작한 시도이면 조회되지 않는다.
        val loginTokenHash = RandomTokenGenerator.hash(loginToken)
        val loginAttempt = loginAttemptRepository.findByLoginTokenHashAndProvider(loginTokenHash, provider)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)

        // 이미 사용했거나 유효 시간이 지난 시도는 앱이 로그인 시작부터 다시 진행해야 한다.
        if (loginAttempt.usedAt != null || !clock.instant().isBefore(loginAttempt.expiresAt)) {
            throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        }

        return loginAttempt
    }

    // 기존 회원 로그인은 AuthFacade가 직접 호출해 여기서 사용 처리를 커밋한다. 이후 토큰 발급이 실패해도 시도는 되살아나지 않는다.
    // 회원가입은 AuthService.signUp의 트랜잭션에 참여해, 가입이 롤백되면 사용 처리도 함께 되돌린다.
    @Transactional
    fun consume(
        loginAttemptId: String,
    ) {
        val usedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)

        // 0행이면 검증하는 사이 만료됐거나 같은 시도를 보낸 다른 요청이 먼저 사용한 경우다.
        if (loginAttemptRepository.markAsUsedIfAvailable(loginAttemptId, usedAt) != 1) {
            throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        }
    }

    // 만료된 시도는 사용 여부와 관계없이 다시 쓸 수 없으므로 한 배치씩 삭제한다.
    @Transactional
    fun deleteExpiredAttempts() {
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        loginAttemptRepository.deleteExpiredBatch(now, properties.cleanupBatchSize)
    }
}
