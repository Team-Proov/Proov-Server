package proov.domain.s3.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.multipart.MultipartHttpServletRequest
import proov.domain.s3.dto.request.IssueImageUploadUrlRequest
import proov.domain.s3.dto.response.ImageUploadResponse
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.s3.facade.S3Facade
import proov.global.common.response.ApiResponse
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Tag(
    name = "S3",
    description = "S3 사진 API",
)
@RestController
@RequestMapping("/api/v1/s3/images")
class S3Controller(
    private val s3Facade: S3Facade,
) {
    @Operation(
        summary = "사진 업로드 API",
        description = "10MB 이하의 JPEG 또는 PNG 사진 한 장을 multipart/form-data의 file 파트로 보내면 서버가 검증한 뒤 저장합니다. 파일 이름의 확장자는 .jpg, .jpeg, .png 중 하나, 파트의 Content-Type은 image/jpeg 또는 image/png여야 하며 둘 다 실제 파일 형식과 같아야 합니다. Lambda로 실행하는 dev 서버는 API Gateway와 Lambda가 바이너리 본문을 base64로 바꿔 전달하므로 약 4MB를 넘는 파일은 받을 수 없습니다. 큰 사진은 업로드 주소 발급 API를 사용합니다.",
    )
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun uploadImage(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestPart("file") file: MultipartFile,
        request: MultipartHttpServletRequest,
    ): ResponseEntity<ApiResponse<ImageUploadResponse>> {
        // 같은 이름으로 여러 장을 보내거나 다른 이름의 파일을 함께 보내면 한 장만 골라 저장하지 않고 거절한다.
        if (request.multiFileMap.values.singleOrNull()?.size != 1) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return ApiResponse.created(s3Facade.uploadImage(userId, file))
    }

    @Operation(
        summary = "사진 업로드 주소 발급 API",
        description = "10MB 이하의 JPEG 또는 PNG 사진 한 장을 S3에 직접 올릴 주소를 발급합니다. 앱은 expiresAt 전에 uploadUrl로 파일 바이트를 PUT하고, uploadHeaders의 헤더를 같은 값으로 보냅니다. 형식이나 크기가 발급 요청과 다르면 S3가 업로드를 거절합니다. 파일이 서버를 거치지 않으므로 요청 본문 한도가 있는 Lambda(dev) 환경에서도 10MB까지 올릴 수 있습니다.",
    )
    @PostMapping("/upload-url")
    fun issueImageUploadUrl(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: IssueImageUploadUrlRequest,
    ): ResponseEntity<ApiResponse<ImageUploadUrlResponse>> {
        val issueImageUploadUrlCommand = request.toCommand()

        return ApiResponse.created(s3Facade.issueImageUploadUrl(userId, issueImageUploadUrlCommand))
    }
}
