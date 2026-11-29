package proov.global.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.Valid

/** 앱·환경마다 다른 Client ID를 외부에서 주입해 다른 앱의 ID 토큰 사용을 차단한다. */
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
    /** 여러 모바일 앱의 audience를 허용하며, 미설정 제공자는 검증기에서 모든 토큰을 거절한다. */
    data class Provider(
        val clientIds: List<String> = emptyList(),
    ) {
        @get:AssertTrue(message = "Client ID 목록에는 공백 값을 넣을 수 없습니다.")
        val hasOnlyNonBlankClientIds: Boolean
            get() = clientIds.all { it.isNotBlank() }
    }
}
