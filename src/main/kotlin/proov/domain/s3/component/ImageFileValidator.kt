package proov.domain.s3.component

import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.policy.ImageUploadPolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.io.IOException
import java.util.HexFormat
import javax.imageio.ImageIO
import javax.imageio.stream.ImageInputStream
import javax.imageio.stream.MemoryCacheImageInputStream

// 서버가 직접 받은 파일이 정책에 맞는 실제 사진인지 저장 전에 확인한다. 통과한 파일의 형식을 반환한다.
object ImageFileValidator {
    // 압축된 파일은 작아도 펼친 픽셀 수가 클 수 있어 해상도에도 상한을 둔다.
    private const val MAX_SIDE_PIXELS = 16_384
    private const val MAX_PIXELS = 64_000_000L

    // 손상 여부만 확인하므로 긴 변이 이 크기가 되도록 줄여 읽는다. 전체 해상도의 픽셀 버퍼를 만들지 않는다.
    private const val PREVIEW_SIDE_PIXELS = 512

    // 모든 PNG 파일의 마지막 12바이트인 IEND 청크다.
    private val PNG_END_CHUNK = HexFormat.of().parseHex("0000000049454e44ae426082")

    fun validate(
        file: MultipartFile,
    ): ImageContentType {
        // 파일을 읽기 전에 크기를 제한해 과도한 메모리 사용과 디코딩 비용을 막는다.
        if (file.size > ImageUploadPolicy.MAX_SIZE_BYTES) {
            throw CustomException(ErrorCode.IMAGE_SIZE_EXCEEDED)
        }
        if (file.isEmpty) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 요청 헤더의 형식, 파일 이름의 확장자와 실제 디코더가 인식한 형식이 모두 같아야 저장한다.
        val contentType = file.contentType?.let(ImageContentType::fromMimeType)
            ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        val formatName = contentType.mimeType.substringAfter('/')
        val fileExtension = file.originalFilename.orEmpty().substringAfterLast('.', "").lowercase()
        if (fileExtension != contentType.extension && fileExtension != formatName) {
            throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        }

        // 이름과 헤더가 맞아도 중간에 잘렸거나 깨진 파일일 수 있어 실제로 디코딩해 본다.
        try {
            file.inputStream.use { fileInput ->
                MemoryCacheImageInputStream(fileInput).use { imageInput ->
                    // PNG 디코더는 픽셀 데이터를 다 읽으면 마지막 청크가 잘려 있어도 성공하므로 파일 끝을 따로 확인한다.
                    // JPEG는 기기가 끝 표시 뒤에 부가 데이터를 붙이기도 해서 디코더의 경고로만 판단한다.
                    if (contentType == ImageContentType.PNG && !endsWithPngEndChunk(imageInput, file.size)) {
                        throw CustomException(ErrorCode.IMAGE_FILE_DAMAGED)
                    }
                    validateImage(imageInput, formatName)
                }
            }
        } catch (exception: IOException) {
            throw CustomException(
                ErrorCode.IMAGE_FILE_DAMAGED,
                cause = exception,
            )
        }

        return contentType
    }

    private fun endsWithPngEndChunk(
        imageInput: ImageInputStream,
        fileSize: Long,
    ): Boolean {
        if (fileSize < PNG_END_CHUNK.size) {
            return false
        }
        val fileEnd = ByteArray(PNG_END_CHUNK.size)
        imageInput.seek(fileSize - PNG_END_CHUNK.size)
        imageInput.readFully(fileEnd)
        imageInput.seek(0)

        return fileEnd.contentEquals(PNG_END_CHUNK)
    }

    private fun validateImage(
        imageInput: ImageInputStream,
        formatName: String,
    ) {
        // 어떤 디코더도 읽지 못하면 사진이 아닌 파일이다.
        val reader = ImageIO.getImageReaders(imageInput).asSequence().firstOrNull()
            ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        try {
            // 확장자와 헤더는 JPEG인데 내용은 PNG인 것처럼 선언과 다르게 인식되는 파일은 받지 않는다.
            if (reader.formatName.lowercase() != formatName) {
                throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
            }

            reader.setInput(imageInput, true, true)
            val width = reader.getWidth(0)
            val height = reader.getHeight(0)
            if (maxOf(width, height) > MAX_SIDE_PIXELS || width.toLong() * height > MAX_PIXELS) {
                throw CustomException(ErrorCode.IMAGE_RESOLUTION_EXCEEDED)
            }

            // 일부 디코더는 끝이 잘린 파일도 경고만 남기고 이미지를 반환한다. 경고가 있으면 정상 사진으로 보지 않는다.
            var hasDecodeWarning = false
            reader.addIIOReadWarningListener { _, _ -> hasDecodeWarning = true }
            val subsampling = (maxOf(width, height) - 1) / PREVIEW_SIDE_PIXELS + 1
            val readParam = reader.defaultReadParam
            readParam.setSourceSubsampling(subsampling, subsampling, 0, 0)
            reader.read(0, readParam).flush()
            if (hasDecodeWarning) {
                throw CustomException(ErrorCode.IMAGE_FILE_DAMAGED)
            }
        } finally {
            reader.dispose()
        }
    }
}
