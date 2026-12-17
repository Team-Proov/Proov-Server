package proov.global.common.pagination

// 저장소가 요청 건수보다 한 건 더 읽은 결과를 페이지로 만든다. 전체 COUNT 조회는 필요하지 않다.
class CursorPage<T> private constructor(
    val items: List<T>,
    val nextCursor: TimeCursor?,
) {
    companion object {
        const val DEFAULT_SIZE = 20
        const val MAX_SIZE = 100

        fun <T> empty(): CursorPage<T> {
            return CursorPage(
                emptyList(),
                null,
            )
        }

        fun <T> from(
            fetchedItems: List<T>,
            size: Int,
            cursorOf: (T) -> TimeCursor,
        ): CursorPage<T> {
            val items = fetchedItems.take(size)

            // 한 건 더 읽혔으면 다음 페이지가 있다. 이번 페이지의 마지막 항목이 다음 조회의 시작 위치다.
            val nextCursor = if (fetchedItems.size > size) {
                cursorOf(items.last())
            } else {
                null
            }

            return CursorPage(items, nextCursor)
        }
    }

    fun <R> map(
        transform: (T) -> R,
    ): CursorPage<R> {
        val mappedItems = items.map(transform)

        return CursorPage(mappedItems, nextCursor)
    }
}
