package proov.domain.s3.dto

import java.time.Instant

// S3가 서명을 검증하는 업로드 주소와, 앱이 같은 값으로 보내야 하는 헤더, 주소를 쓸 수 있는 마지막 시각이다.
class PresignedImageUpload private constructor(
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: Instant,
) {
    companion object {
        fun of(
            url: String,
            headers: Map<String, String>,
            expiresAt: Instant,
        ): PresignedImageUpload {
            return PresignedImageUpload(url, headers, expiresAt)
        }
    }
}
