package proov.domain.s3.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.dto.response.PhotoUploadResponse
import proov.domain.s3.service.S3Service
import proov.global.common.response.ApiResponse
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Tag(
    name = "S3",
    description = "앱 사진 업로드",
)
@RestController
@RequestMapping("/api/v1/s3/photos")
class S3Controller(
    private val s3Service: S3Service,
) {
    @Operation(
        summary = "사진 업로드 API",
        description = "10MB 이하의 JPEG 또는 PNG 사진 한 장을 전송합니다.",
    )
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun uploadPhoto(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestPart("file") files: List<MultipartFile>,
    ): ResponseEntity<ApiResponse<PhotoUploadResponse>> {
        val file = files.singleOrNull() ?: throw CustomException(ErrorCode.INVALID_INPUT)

        return ApiResponse.created(
            s3Service.upload(userId, file),
        )
    }
}
