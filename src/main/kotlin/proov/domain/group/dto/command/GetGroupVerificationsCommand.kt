package proov.domain.group.dto.command

// cursor는 공용 CursorPage가 반환한 마지막 인증 ID다. 첫 페이지는 null이며 별도 커서 인코딩을 만들지 않는다.
// 크기와 커서 길이는 요청 DTO가 공용 제한으로 검사하고, 저장소는 ID 내림차순과 id < cursor로 이어 읽는다.
class GetGroupVerificationsCommand(
    val groupId: String,
    val cursor: String?,
    val size: Int,
)
