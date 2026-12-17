package proov.global.common.pagination

// 최근 순 목록의 한 페이지와, 다음 페이지를 읽기 시작할 위치다.
// 목록은 ID(TSID)의 내림차순으로 읽는다. TSID는 만든 시각 순서로 커지므로 ID 역순이 곧 최근 순이다.
// 그래서 커서는 따로 만들지 않고 이 페이지 마지막 항목의 ID를 그대로 쓴다. 다음 요청은 그 ID보다 작은 것부터 읽는다.
class CursorPage<T> private constructor(
    val items: List<T>,
    // 응답의 nextCursor로 그대로 나간다. 다음 페이지가 없으면 null이다.
    val nextCursor: String?,
) {
    companion object {
        const val DEFAULT_SIZE = 20
        const val MAX_SIZE = 100

        // 커서로 받는 ID(TSID)의 글자 수다. 요청 DTO가 이 길이가 아닌 커서를 입력 오류로 거절한다.
        const val CURSOR_LENGTH = 13

        // 서비스가 저장소에서 size보다 한 건 더 읽어 온 결과를 넘겨 페이지를 만든다.
        // 전체 건수를 세는 조회 없이, 한 건이 더 읽혔는지로 다음 페이지가 있는지 판단한다.
        // cursorOf는 항목에서 정렬 기준인 ID를 꺼낸다.
        fun <T> of(
            fetchedItems: List<T>,
            size: Int,
            cursorOf: (T) -> String,
        ): CursorPage<T> {
            val items = fetchedItems.take(size)
            val nextCursor = if (fetchedItems.size > size) {
                cursorOf(items.last())
            } else {
                null
            }

            return CursorPage(items, nextCursor)
        }
    }
}
