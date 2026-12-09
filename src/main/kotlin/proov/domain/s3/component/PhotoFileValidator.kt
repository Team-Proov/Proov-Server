package proov.domain.s3.component

import org.springframework.web.multipart.MultipartFile
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.io.IOException
import java.util.HexFormat
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

internal object PhotoFileValidator {
    const val MAX_BYTES = 10_000_000L
    private const val MAX_SIDE = 16_384
    private const val MAX_PIXELS = 64_000_000L
    private const val PREVIEW_SIDE = 512

    fun validate(
        file: MultipartFile,
    ): String {
        // 파일을 읽기 전에 크기를 제한해 과도한 메모리·디코딩 비용을 막는다.
        if (file.size > MAX_BYTES) {
            throw CustomException(ErrorCode.PAYLOAD_TOO_LARGE)
        }
        if (file.isEmpty) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }
        val extension = file.originalFilename.orEmpty().substringAfterLast('.', "").lowercase()
        val format = when (extension) {
            "jpg", "jpeg" -> "jpeg"
            "png" -> "png"
            else -> throw CustomException(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
        }
        val contentType = "image/$format"
        // 확장자·요청 헤더·실제 디코더가 모두 같은 형식이어야 저장한다.
        if (!contentType.equals(
            file.contentType,
            ignoreCase = true,
        )
        ) {
            throw CustomException(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
        }

        // 파일명과 헤더가 일치해도 손상된 이미지일 수 있다. 전체 해상도의 픽셀 버퍼를 만들지 않고 디코딩한다.
        try {
            file.inputStream.use { input ->
                MemoryCacheImageInputStream(input).use { image ->
                    validateImage(image, file.size, format)
                }
            }
        } catch (exception: IOException) {
            throw CustomException(
                ErrorCode.INVALID_INPUT,
                cause = exception,
            )
        }

        return contentType
    }

    private fun validateImage(
        image: MemoryCacheImageInputStream,
        size: Long,
        format: String,
    ) {
        val reader = ImageIO.getImageReaders(image).asSequence().firstOrNull()
            ?: throw CustomException(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
        try {
            // 확장자와 달리 인식되는 파일은 허용하지 않는다.
            if (!format.equals(
                reader.formatName,
                ignoreCase = true,
            )
            ) {
                throw CustomException(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
            }
            // 일부 디코더는 파일의 끝이 잘려도 미리보기를 반환한다.
            val end = if (format == "jpeg") {
                JPEG_END
            } else {
                PNG_END
            }
            if (size < end.size) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }
            image.seek(size - end.size)
            if (!ByteArray(end.size).also(image::readFully).contentEquals(end)) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }
            image.seek(0)

            reader.setInput(image, true, true)
            val width = reader.getWidth(0)
            val height = reader.getHeight(0)
            // 압축 파일은 작아도 펼친 픽셀 수가 클 수 있으므로 해상도 상한도 적용한다.
            if (maxOf(width, height) > MAX_SIDE || width.toLong() * height > MAX_PIXELS
            ) {
                throw CustomException(ErrorCode.PAYLOAD_TOO_LARGE)
            }
            var damaged = false
            reader.addIIOReadWarningListener { _, _ -> damaged = true }
            val sample = (
                maxOf(width, height) - 1
                ) / PREVIEW_SIDE + 1
            val params = reader.defaultReadParam.apply {
                setSourceSubsampling(sample, sample, 0, 0)
            }
            reader.read(0, params).flush()
            // 디코더가 경고만 남기고 반환한 손상 이미지도 정상 업로드로 취급하지 않는다.
            if (damaged) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }
        } finally {
            reader.dispose()
        }
    }

    private val JPEG_END = HexFormat.of().parseHex("ffd9")
    private val PNG_END = HexFormat.of().parseHex("0000000049454e44ae426082")
}
