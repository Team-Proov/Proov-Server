package proov.domain.auth.store

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import proov.global.config.AuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

class SignupTokenStoreTests : StringSpec({
    "Redis 조회 장애를 토큰 만료와 구분한다" {
        val redis = mockk<StringRedisTemplate>()
        val values = mockk<ValueOperations<String, String>>()
        every { redis.opsForValue() } returns values
        every { values.get(any<String>()) } throws RedisConnectionFailureException("unavailable")
        val store = SignupTokenStore(redis, JsonMapper(), AuthProperties(), Clock.systemUTC())
        shouldThrow<CustomException> { store.find("signup") }.errorCode shouldBe ErrorCode.AUTH_STORAGE_UNAVAILABLE
    }
    "DB 커밋 후 Redis 정리 장애는 가입 성공을 뒤집지 않는다" {
        val redis = mockk<StringRedisTemplate>()
        every { redis.delete(any<String>()) } throws RedisConnectionFailureException("unavailable")
        val store = SignupTokenStore(redis, JsonMapper(), AuthProperties(), Clock.systemUTC())
        shouldNotThrowAny { store.removeAfterSignup("signup") }
    }
})
