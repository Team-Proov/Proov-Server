package proov.domain.s3.dto.response

import io.swagger.v3.oas.annotations.media.Schema

// 프로필, 모임, 인증 응답이 함께 쓰는 사진 한 장이다.
class ImageResponse private constructor(
    @field:Schema(description = "사진 ID. 조회 주소는 응답마다 달라지므로 앱의 이미지 캐시 키로 사용")
    val imageId: String,

    @field:Schema(description = "사진을 내려받는 주소. 발급 후 짧은 시간(기본 5분) 동안만 유효")
    val url: String,
) {
    companion object {
        fun of(
            imageId: String,
            url: String,
        ): ImageResponse {
            return ImageResponse(imageId, url)
        }
    }
}
