package proov.domain.s3.dto.command

// 올리려는 사진의 형식과 크기다. 허용 여부는 서비스가 정책으로 판단한다.
class IssueImageUploadUrlCommand(
    val contentType: String,
    val contentLength: Long,
)
