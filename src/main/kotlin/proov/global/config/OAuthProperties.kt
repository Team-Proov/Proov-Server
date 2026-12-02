package proov.global.config

import jakarta.validation.Valid
import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

// 환경별 Client ID를 ID 토큰의 aud와 비교해 다른 앱에 발급된 토큰의 사용을 막는다.
@Validated
@ConfigurationProperties(prefix = "proov.oauth")
data class OAuthProperties(
    @field:Valid
    val apple: Provider = Provider(),

    @field:Valid
    val kakao: Provider = Provider(),

    @field:Valid
    val google: Provider = Provider(),
) {
    // 여러 앱의 audience를 허용한다. 빈 목록은 해당 제공자를 사용하지 않는 설정이며 모든 토큰을 거절한다.
    data class Provider(
        val clientIds: List<String> = emptyList(),
    ) {
        @get:AssertTrue(message = "Client ID 목록에는 공백 값을 넣을 수 없습니다.")
        val hasOnlyNonBlankClientIds: Boolean
            get() = clientIds.all { it.isNotBlank() }
    }
}
