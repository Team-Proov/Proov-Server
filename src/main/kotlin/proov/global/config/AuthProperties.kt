package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/** 운영 정책을 코드 변경 없이 조정하되 잘못된 유효기간으로 실행되는 것을 막는다. */
@Validated
@ConfigurationProperties(prefix = "proov.auth")
data class AuthProperties(
    /** ID 토큰을 해당 로그인 시도에 묶고 재전송 가능한 시간을 제한한다. */
    val loginChallengeTtl: Duration = Duration.ofMinutes(5),
    /** 실패한 연결 해제를 주기적으로 수거하되 DB 폴링 빈도를 제한한다. */
    val unlinkRetryDelay: Duration = Duration.ofSeconds(30),
    /** 가입을 중단한 소셜 신원이 저장소에 무기한 남지 않도록 제한한다. */
    val signupTokenTtl: Duration = Duration.ofMinutes(10),
    /** 장기 인증 정보의 사용 기간을 제한한다. 고정 표준값이 아닌 서비스 초기 정책이다. */
    val refreshTokenTtl: Duration = Duration.ofDays(30),
    /** 정상 중복 요청을 탈취로 즉시 판단하지 않되 이전 토큰은 재발급하지 않는다. */
    val refreshReuseGrace: Duration = Duration.ofSeconds(10),
) {
    @get:AssertTrue(message = "가입·재발급 유효기간은 양수이고 재사용 유예보다 길어야 합니다.")
    val isTimingValid: Boolean
        get() = unlinkRetryDelay >= Duration.ofSeconds(1) && loginChallengeTtl >= Duration.ofSeconds(1) && signupTokenTtl >= Duration.ofSeconds(1) &&
            refreshTokenTtl > refreshReuseGrace && refreshReuseGrace >= Duration.ofSeconds(1)
}
