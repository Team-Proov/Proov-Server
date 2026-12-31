package proov.domain.s3.policy

import proov.domain.s3.enums.ImageContentType

// 앱이 올리는 사진의 크기 상한과 S3 객체 키 규칙이다. 프로필, 모임 대표, 인증 사진이 같은 기준을 쓴다.
object ImageUploadPolicy {
    // 화면 안내의 10MB를 10,000,000바이트로 정한다.
    const val MAX_SIZE_BYTES = 10_000_000L

    // 일반 사진은 회원별 경로에, 가입 사진은 가입용 경로에 둔다. 파일 이름은 서버가 발급한 ID와 형식으로 만든다.
    fun objectKey(
        directory: String,
        imageId: String,
        contentType: ImageContentType,
    ): String {
        return "images/$directory/$imageId.${contentType.extension}"
    }
}
