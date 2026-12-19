package proov.domain.s3.enums

// 올릴 수 있는 사진 형식이다. mimeType은 업로드 주소 서명과 S3 객체의 Content-Type에, extension은 객체 키에 쓴다.
enum class PhotoContentType(
    val mimeType: String,
    val extension: String,
) {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    ;

    companion object {
        // MIME 형식은 대소문자를 구분하지 않으므로 대소문자만 다른 값은 같은 형식으로 본다. 허용하지 않는 형식이면 null이다.
        fun fromMimeType(
            mimeType: String,
        ): PhotoContentType? {
            return entries.firstOrNull { it.mimeType == mimeType.lowercase() }
        }
    }
}
