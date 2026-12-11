package proov.domain.s3

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.mock.web.MockMultipartFile
import proov.domain.s3.component.PhotoFileValidator
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import javax.imageio.ImageIO

class PhotoFileValidatorTest :
    FunSpec({
        val png = ByteArrayOutputStream().use {
            ImageIO.write(
                BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB),
                "png",
                it,
            )
            it.toByteArray()
        }

        fun file(
            bytes: ByteArray,
        ): org.springframework.mock.web.MockMultipartFile {
            return MockMultipartFile("file", "photo.png", "image/png", bytes)
        }

        test("실제 PNG가 정확히 10MB이면 허용하고 1바이트 초과하면 거절한다") {
            // IEND 앞에 유효한 PNG 부가 청크를 넣어 실제 이미지로 경계를 검증한다.
            val type = "paDd".toByteArray(Charsets.US_ASCII)
            val padding = ByteArray(PhotoFileValidator.MAX_BYTES.toInt() - png.size - 12)
            val checksum = CRC32().apply {
                update(type)
                update(padding)
            }
            val boundary = ByteArrayOutputStream().use { out ->
                DataOutputStream(out).use { data ->
                    data.write(
                        png,
                        0,
                        png.size - 12,
                    )
                    data.writeInt(padding.size)
                    data.write(type)
                    data.write(padding)
                    data.writeInt(checksum.value.toInt())
                    data.write(
                        png,
                        png.size - 12,
                        12,
                    )
                }
                out.toByteArray()
            }
            PhotoFileValidator.validate(file(boundary)) shouldBe "image/png"
            shouldThrow<CustomException> { PhotoFileValidator.validate(file(boundary.copyOf(boundary.size + 1))) }.errorCode shouldBe ErrorCode.PAYLOAD_TOO_LARGE
        }

        test("픽셀 수와 한 변의 길이를 디코딩 전에 검사한다") {
            for ((width, height) in listOf(
                10_000 to 10_000,
                20_000 to 2,
            )) {
                val oversized = png.copyOf()
                val header = java.nio.ByteBuffer.wrap(oversized)
                header.putInt(16, width)
                header.putInt(20, height)
                val checksum = CRC32().apply {
                    update(oversized, 12, 17)
                }
                header.putInt(
                    29,
                    checksum.value.toInt(),
                )
                shouldThrow<CustomException> { PhotoFileValidator.validate(file(oversized)) }.errorCode shouldBe ErrorCode.PAYLOAD_TOO_LARGE
            }
        }

        test("빈 사진과 끝이 잘린 사진을 거절한다") {
            for (bytes in listOf(
                byteArrayOf(),
                png.copyOf(png.size - 5),
            )) {
                shouldThrow<CustomException> { PhotoFileValidator.validate(file(bytes)) }.errorCode shouldBe ErrorCode.INVALID_INPUT
            }
        }
    })
