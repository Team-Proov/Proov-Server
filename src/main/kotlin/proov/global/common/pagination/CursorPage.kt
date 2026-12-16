package proov.global.common.pagination

// 저장소가 요청 건수보다 한 건 더 읽은 결과를 페이지로 만든다. 전체 COUNT 조회는 필요하지 않다.
class CursorPage<T> private constructor(
    val items: List<T>,
    val nextCursor: TimeCursor?,
) {
    fun <R> map(
        transform: (T) -> R,
    ): CursorPage<R> {
        return CursorPage(items.map(transform), nextCursor)
    }

    companion object {
        const val DEFAULT_SIZE = 20
        const val MAX_SIZE = 100

        fun <T> empty(): CursorPage<T> {
            return CursorPage(emptyList(), null)
        }

        fun <T> from(
            fetchedItems: List<T>,
            size: Int,
            cursorOf: (T) -> TimeCursor,
        ): CursorPage<T> {
            val items = fetchedItems.take(size)
            val nextCursor = if (fetchedItems.size > size) cursorOf(items.last()) else null

            return CursorPage(items, nextCursor)
        }
    }
}
