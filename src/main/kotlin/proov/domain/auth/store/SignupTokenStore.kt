package proov.domain.auth.store

import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import proov.domain.auth.dto.SignupIdentity
import proov.domain.auth.token.OpaqueTokens
import proov.global.auth.jwt.dto.TokenDto
import proov.global.config.AuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/** DB 회원을 미리 만들지 않고, 소셜 인증 결과만 TTL 동안 공유한다. */
@Component
class SignupTokenStore(
    private val redisTemplate: StringRedisTemplate,
    private val jsonMapper: JsonMapper,
    private val properties: AuthProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun issue(
        identity: SignupIdentity,
    ): TokenDto {
        val signupToken = OpaqueTokens.generate()
        try {
            redisTemplate.opsForValue().set(key(signupToken), jsonMapper.writeValueAsString(identity), properties.signupTokenTtl)
        } catch (exception: DataAccessException) {
            throw CustomException(ErrorCode.AUTH_STORAGE_UNAVAILABLE, cause = exception)
        }
        return TokenDto.of(signupToken, clock.instant().plus(properties.signupTokenTtl))
    }

    fun find(
        signupToken: String,
    ): SignupIdentity {
        val serializedIdentity = try {
            redisTemplate.opsForValue().get(key(signupToken))
        } catch (exception: DataAccessException) {
            throw CustomException(ErrorCode.AUTH_STORAGE_UNAVAILABLE, cause = exception)
        } ?: throw CustomException(ErrorCode.SIGNUP_TOKEN_INVALID)
        return jsonMapper.readValue(serializedIdentity, SignupIdentity::class.java)
    }

    fun removeAfterSignup(
        signupToken: String,
    ) {
        // DB 커밋 후 정리 실패가 이미 완료된 가입을 실패 응답으로 바꾸지 않게 한다.
        try {
            redisTemplate.delete(key(signupToken))
        } catch (exception: DataAccessException) {
            log.warn("가입 임시 데이터 정리 실패; TTL 만료로 정리됩니다. type={}", exception.javaClass.simpleName)
        }
    }

    private fun key(
        signupToken: String,
    ): String {
        return "auth:signup:${OpaqueTokens.hash(signupToken)}"
    }
}
