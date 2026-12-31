package proov.domain.s3.component

import org.springframework.core.io.InputStreamSource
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

// 서버로 받은 파일과 S3에서 읽은 파일에 같은 크기, 형식, 해상도와 디코딩 검사를 적용한다.
object ImageFileValidator {
    // 압축된 파일은 작아도 펼친 픽셀 수가 클 수 있어 해상도에도 상한을 둔다.
    private const val MAX_SIDE_PIXELS = 16_384
    private const val MAX_PIXELS = 64_000_000L

    // 점진적 JPEG는 스캔을 읽을 때마다 이미지 전체를 다시 계산하므로, 작은 파일에 스캔을 수천 개 넣으면
    // 파일 크기에 비해 디코딩이 매우 오래 걸린다. 보통 점진적 JPEG의 스캔은 10개 안팎이라 100개를 넘으면 디코딩하지 않는다.
    private const val MAX_JPEG_SCANS = 100

    // 손상 여부만 확인하므로 긴 변이 이 크기가 되도록 줄여 읽는다. 전체 해상도의 픽셀 버퍼를 만들지 않는다.
    private const val PREVIEW_SIDE_PIXELS = 512

    // 모든 PNG 파일의 마지막 12바이트인 IEND 청크다.
    private val PNG_END_CHUNK = HexFormat.of().parseHex("0000000049454e44ae426082")

    // JPEG 마커는 FF 다음의 종류 바이트로 구분한다. 압축 데이터 안의 FF는 FF00으로 쓰고,
    // 재시작 마커(RST0~RST7)는 압축 데이터 사이에 끼므로 세그먼트 경계로 보지 않는다.
    private const val JPEG_MARKER_PREFIX = 0xFF
    private const val JPEG_STUFFED_ZERO = 0x00
    private val JPEG_RESTART_MARKERS = 0xD0..0xD7
    private const val JPEG_START_OF_IMAGE = 0xD8
    private const val JPEG_END_OF_IMAGE = 0xD9
    private const val JPEG_START_OF_SCAN = 0xDA
    private const val JPEG_TEMPORARY = 0x01

    // 세그먼트 길이 값에는 길이 필드 자신의 2바이트가 포함된다.
    private const val JPEG_LENGTH_FIELD_BYTES = 2
    private const val END_OF_STREAM = -1

    // 서버 업로드는 앱이 보낸 원본 파일 이름과 파트의 형식을 확인한다.
    fun validate(
        file: MultipartFile,
    ): ImageContentType {
        return validate(file.originalFilename, file.contentType, file.size, file)
    }

    // 직접 업로드는 원본 파일 이름 대신 서버가 발급한 객체 키의 확장자를 실제 형식과 대조한다.
    fun validate(
        fileName: String?,
        mimeType: String?,
        fileSize: Long,
        content: InputStreamSource,
    ): ImageContentType {
        // 파일을 읽기 전에 크기를 제한해 과도한 메모리 사용과 디코딩 비용을 막는다.
        if (fileSize > ImageUploadPolicy.MAX_SIZE_BYTES) {
            throw CustomException(ErrorCode.IMAGE_SIZE_EXCEEDED)
        }
        if (fileSize <= 0) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 요청 헤더의 형식, 파일 이름의 확장자와 실제 디코더가 인식한 형식이 모두 같아야 저장한다.
        val contentType = mimeType?.let(ImageContentType::fromMimeType)
            ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        val formatName = contentType.mimeType.substringAfter('/')
        val fileExtension = fileName.orEmpty().substringAfterLast('.', "").lowercase()
        if (fileExtension != contentType.extension && fileExtension != formatName) {
            throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        }

        // 이름과 헤더가 맞아도 내용의 형식이 다르거나 중간에 잘렸거나 깨진 파일일 수 있어 실제로 디코딩해 본다.
        try {
            content.inputStream.use { fileInput ->
                MemoryCacheImageInputStream(fileInput).use { imageInput ->
                    validateImage(imageInput, contentType, formatName, fileSize)
                }
            }
        } catch (exception: CustomException) {
            throw exception
        } catch (exception: IOException) {
            throw CustomException(
                ErrorCode.IMAGE_FILE_DAMAGED,
                cause = exception,
            )
        } catch (exception: RuntimeException) {
            // 디코더는 손상된 입력에서 IOException 대신 IllegalArgumentException, ArrayIndexOutOfBoundsException 같은
            // 확인되지 않은 예외를 던지기도 한다. 서버 오류가 아니라 손상된 사진으로 안내한다.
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
        contentType: ImageContentType,
        formatName: String,
        fileSize: Long,
    ) {
        // 어떤 디코더도 읽지 못하면 사진이 아닌 파일이다.
        val reader = ImageIO.getImageReaders(imageInput).asSequence().firstOrNull()
            ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        try {
            // 확장자와 헤더는 PNG인데 내용은 JPEG인 것처럼 선언과 다르게 인식되는 파일은 받지 않는다.
            // 형식별 구조 검사보다 먼저 확인해 다른 형식의 사진을 손상된 파일로 안내하지 않는다.
            if (reader.formatName.lowercase() != formatName) {
                throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
            }

            // 디코더가 확인하지 못하는 구조를 실제 형식에 맞춰 디코딩 전에 확인한다.
            val isStructureValid = when (contentType) {
                // PNG 디코더는 픽셀 데이터를 다 읽으면 마지막 청크가 잘려 있어도 성공하므로 파일 끝을 따로 확인한다.
                ImageContentType.PNG -> endsWithPngEndChunk(imageInput, fileSize)

                // JPEG는 기기가 끝 표시 뒤에 부가 데이터를 붙이기도 해서 잘림은 디코더의 경고로 판단하고, 스캔 수만 미리 센다.
                ImageContentType.JPEG -> countJpegScans(imageInput) <= MAX_JPEG_SCANS
            }
            if (!isStructureValid) {
                throw CustomException(ErrorCode.IMAGE_FILE_DAMAGED)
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

    // 파일 처음부터 세그먼트 길이를 따라가며 EOI까지의 스캔(SOS) 수를 센다. 상한을 넘으면 더 읽지 않는다.
    // 메타데이터 세그먼트 안의 썸네일과 EOI 뒤에 붙은 부가 데이터는 건너뛰므로 세지 않는다.
    private fun countJpegScans(
        imageInput: ImageInputStream,
    ): Int {
        var scanCount = 0
        var marker = readNextJpegMarker(imageInput)
        while (marker != END_OF_STREAM && marker != JPEG_END_OF_IMAGE && scanCount <= MAX_JPEG_SCANS) {
            // SOI와 TEM은 길이 없이 마커만 있다. 다른 세그먼트는 길이만큼 건너뛰고, SOS 뒤의 압축 데이터는 다음 마커를 찾으며 지나간다.
            // 길이 값이 잘못돼 음수가 되면 뒤로 돌아가 같은 마커를 다시 읽게 되므로 건너뛰지 않는다.
            if (marker != JPEG_START_OF_IMAGE && marker != JPEG_TEMPORARY) {
                val payloadLength = imageInput.readUnsignedShort() - JPEG_LENGTH_FIELD_BYTES
                imageInput.skipBytes(maxOf(payloadLength, 0).toLong())
            }
            if (marker == JPEG_START_OF_SCAN) {
                scanCount++
            }
            marker = readNextJpegMarker(imageInput)
        }
        imageInput.seek(0)

        return scanCount
    }

    // 다음 마커의 종류 바이트를 반환한다. 압축 데이터의 FF00, 재시작 마커, 마커 앞의 채움 바이트 FF는 건너뛴다.
    private fun readNextJpegMarker(
        imageInput: ImageInputStream,
    ): Int {
        var previous = imageInput.read()
        while (previous != END_OF_STREAM) {
            val current = imageInput.read()
            val isMarker = previous == JPEG_MARKER_PREFIX &&
                current != JPEG_STUFFED_ZERO &&
                current != JPEG_MARKER_PREFIX &&
                current !in JPEG_RESTART_MARKERS
            if (isMarker) {
                return current
            }
            previous = current
        }

        return END_OF_STREAM
    }
}
