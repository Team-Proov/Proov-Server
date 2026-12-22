package proov.global.config

import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 사진을 두는 S3 버킷과 서명 주소의 유효 시간, 정리 작업의 처리량을 환경별로 주입한다.
@Validated
@ConfigurationProperties(prefix = "proov.s3")
data class S3Properties(
    // 비공개 버킷 이름이다. 비어 있으면 서버는 그대로 기동하고 사진 API만 503으로 응답한다.
    val bucket: String = "",

    // 버킷이 있는 리전이다. 서명에 포함되므로 실제 버킷 리전과 다르면 S3가 업로드를 거절한다.
    @field:NotBlank
    val region: String = "ap-northeast-2",

    // 앱이 발급받은 주소로 업로드를 시작할 수 있는 시간이다. 정리 작업은 이 시간이 지난 사진만 지운다.
    val uploadUrlTtl: Duration = Duration.ofMinutes(10),

    // 화면에 내려준 사진 조회 주소를 쓸 수 있는 시간이다.
    val viewUrlTtl: Duration = Duration.ofMinutes(5),

    // 정리 작업이 한 번에 지우는 사진 수다. S3 일괄 삭제 요청 한 번의 상한이 1,000개다.
    @field:Min(1)
    @field:Max(1_000)
    val cleanupBatchSize: Int = 100,
) {
    // 업로드 주소가 살아 있는 사진은 정리 대상이어도 지우지 않으므로, 미첨부 사진 보존 기간(24시간)보다 훨씬 짧게 제한한다.
    // 길게 두면 정리 대상 사진의 객체와 기록이 그만큼 늦게 지워진다.
    @get:AssertTrue(message = "업로드 주소 유효 시간은 1초 이상 1시간 이하여야 합니다.")
    val isUploadUrlTtlValid: Boolean
        get() = uploadUrlTtl >= Duration.ofSeconds(1) && uploadUrlTtl <= MAX_UPLOAD_URL_TTL

    @get:AssertTrue(message = "조회 주소 유효 시간은 1초 이상 7일 이하여야 합니다.")
    val isViewUrlTtlValid: Boolean
        get() = viewUrlTtl >= Duration.ofSeconds(1) && viewUrlTtl <= MAX_SIGNATURE_TTL

    companion object {
        // SigV4 서명 주소의 최대 유효 기간이다.
        val MAX_SIGNATURE_TTL: Duration = Duration.ofDays(7)

        // 업로드 주소 유효 시간의 상한이다.
        val MAX_UPLOAD_URL_TTL: Duration = Duration.ofHours(1)
    }
}
