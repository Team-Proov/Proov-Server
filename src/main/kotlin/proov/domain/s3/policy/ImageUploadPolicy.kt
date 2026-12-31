package proov.domain.s3.policy

import proov.domain.s3.enums.ImageContentType

// 앱이 올리는 사진의 크기 상한과 S3 객체 키 규칙이다. 프로필, 모임 대표, 인증 사진이 같은 기준을 쓴다.
object ImageUploadPolicy {
    // 화면 안내의 10MB를 10,000,000바이트로 정한다.
    const val MAX_SIZE_BYTES = 10_000_000L

    // 원본 파일 이름은 쓰지 않는다. 소유 회원별 경로 아래에 서버가 만든 ID와 형식에 맞는 확장자만 둔다.
    fun objectKey(
        ownerUserId: String,
        imageId: String,
        contentType: ImageContentType,
    ): String {
        return "images/$ownerUserId/$imageId.${contentType.extension}"
    }
}
