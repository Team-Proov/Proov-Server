package proov.domain.s3.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.multipart.MultipartHttpServletRequest
import proov.domain.s3.dto.request.IssueImageUploadUrlRequest
import proov.domain.s3.dto.response.ImageUploadCompletedResponse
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
        description = "10MB 이하의 JPEG 또는 PNG 사진 한 장을 S3에 직접 올릴 주소를 발급합니다. 앱은 expiresAt 전에 uploadUrl로 파일을 PUT하고 If-None-Match: *를 포함해 uploadHeaders 전체를 그대로 보냅니다. 같은 주소로 덮어쓸 수 없습니다. PUT 응답을 받지 못해 다시 보내고 S3가 412를 반환하면 완료 확인을 호출합니다. PUT을 마친 뒤에는 POST /api/v1/s3/images/{imageId}/complete로 업로드 완료를 확인받아야 imageId를 프로필, 모임, 인증 API에 전달할 수 있습니다. 파일을 S3로 보내므로 요청 본문 한도가 있는 Lambda(dev) 환경에서도 10MB까지 올릴 수 있습니다.",
    )
    @PostMapping("/upload-url")
    fun issueImageUploadUrl(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: IssueImageUploadUrlRequest,
    ): ResponseEntity<ApiResponse<ImageUploadUrlResponse>> {
        val issueImageUploadUrlCommand = request.toCommand()

        return ApiResponse.created(s3Facade.issueImageUploadUrl(userId, issueImageUploadUrlCommand))
    }

    @Operation(
        summary = "사진 업로드 완료 확인 API",
        description = "업로드 주소로 PUT을 마친 뒤 호출합니다. 서버가 S3에서 파일을 읽어 크기, 객체 키의 확장자, MIME 형식, 해상도와 실제 내용을 검사합니다. 검증을 통과하면 해당 ID를 프로필, 모임, 인증 API에 전달할 수 있고 재확인도 200으로 응답합니다. 검증에 실패한 파일은 새 주소를 발급받아 다시 올립니다. 서버로 직접 올린 사진은 이미 완료 상태이므로 호출하지 않아도 됩니다.",
    )
    @PostMapping("/{imageId}/complete")
    fun completeImageUpload(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable imageId: String,
    ): ResponseEntity<ApiResponse<ImageUploadCompletedResponse>> {
        return ApiResponse.ok(s3Facade.completeImageUpload(userId, imageId))
    }
}
