package proov.global.config

import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 사진을 두는 S3 버킷과 업로드 주소의 유효 시간을 환경별로 주입한다.
@Validated
@ConfigurationProperties(prefix = "proov.s3")
data class S3Properties(
    // 비공개 버킷 이름이다. 비어 있으면 서버는 그대로 기동하고 사진 API만 503으로 응답한다.
    val bucket: String = "",

    // 버킷이 있는 리전이다. 서명에 포함되므로 실제 버킷 리전과 다르면 S3가 업로드를 거절한다.
    @field:NotBlank
    val region: String = "ap-northeast-2",

    // 앱이 발급받은 주소로 업로드를 시작할 수 있는 시간이다.
    val uploadUrlTtl: Duration = Duration.ofMinutes(10),
) {
    @get:AssertTrue(message = "업로드 주소 유효 시간은 1초 이상 7일 이하여야 합니다.")
    val isUploadUrlTtlValid: Boolean
        get() = uploadUrlTtl >= Duration.ofSeconds(1) && uploadUrlTtl <= MAX_SIGNATURE_TTL

    companion object {
        // SigV4 서명 주소의 최대 유효 기간이다.
        val MAX_SIGNATURE_TTL: Duration = Duration.ofDays(7)
    }
}
