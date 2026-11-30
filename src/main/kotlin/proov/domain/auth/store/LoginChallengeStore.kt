package proov.domain.auth.store

import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import proov.domain.auth.dto.LoginChallenge
import proov.domain.auth.dto.response.LoginChallengeResponse
import proov.domain.auth.token.OpaqueTokens
import proov.domain.user.enums.SocialProvider
import proov.global.config.AuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

@Component
class LoginChallengeStore(
    private val redisTemplate: StringRedisTemplate,
    private val jsonMapper: JsonMapper,
    private val properties: AuthProperties,
    private val clock: Clock,
) {
    fun issue(
        provider: SocialProvider,
    ): LoginChallengeResponse {
        val loginToken = OpaqueTokens.generate()
        val challenge = LoginChallenge(provider, OpaqueTokens.generate())
        accessStorage {
            redisTemplate.opsForValue().set(key(loginToken), jsonMapper.writeValueAsString(challenge), properties.loginChallengeTtl)
        }
        return LoginChallengeResponse.of(loginToken, challenge.nonce, clock.instant().plus(properties.loginChallengeTtl))
    }

    fun find(
        loginToken: String,
        provider: SocialProvider,
    ): LoginChallenge {
        val serialized = accessStorage { redisTemplate.opsForValue().get(key(loginToken)) }
            ?: throw CustomException(ErrorCode.LOGIN_CHALLENGE_INVALID)
        val challenge = jsonMapper.readValue(serialized, LoginChallenge::class.java)
        if (challenge.provider != provider) throw CustomException(ErrorCode.LOGIN_CHALLENGE_INVALID)
        return challenge
    }

    fun consume(
        loginToken: String,
        expectedChallenge: LoginChallenge,
    ) {
        // 서명 검증 후 GETDEL로 소비해 잘못된 토큰의 재시도는 허용하고 동시 재전송은 한 번만 통과시킨다.
        val serialized = accessStorage { redisTemplate.opsForValue().getAndDelete(key(loginToken)) }
            ?: throw CustomException(ErrorCode.LOGIN_CHALLENGE_INVALID)
        if (jsonMapper.readValue(serialized, LoginChallenge::class.java) != expectedChallenge) {
            throw CustomException(ErrorCode.LOGIN_CHALLENGE_INVALID)
        }
    }

    private fun key(
        loginToken: String,
    ): String {
        return "auth:challenge:" + OpaqueTokens.hash(loginToken)
    }

    private fun <T> accessStorage(
        operation: () -> T,
    ): T {
        try {
            return operation()
        } catch (exception: DataAccessException) {
            throw CustomException(ErrorCode.AUTH_STORAGE_UNAVAILABLE, cause = exception)
        }
    }
}
