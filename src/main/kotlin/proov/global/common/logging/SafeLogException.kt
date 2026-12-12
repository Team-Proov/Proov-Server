package proov.global.common.logging

import java.util.Collections
import java.util.IdentityHashMap

// 예외 메시지에는 토큰이나 외부 응답이 섞일 수 있어 클래스 이름과 호출 스택만 복사한다.
// ERROR를 기록할 때만 만들고 원본 예외는 바꾸지 않아 응답 분류와 장애 추적에 영향을 주지 않는다.
internal fun Throwable.forSafeLogging(): Throwable {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())

    fun copyWithoutMessage(
        exception: Throwable,
        depth: Int,
    ): Throwable {
        visited.add(exception)
        val safeException = RuntimeException(exception.javaClass.name)
        safeException.stackTrace = exception.stackTrace

        val cause = exception.cause
        if (cause != null && depth < MAX_CAUSE_DEPTH && cause !in visited) {
            safeException.initCause(
                copyWithoutMessage(
                    cause,
                    depth + 1,
                ),
            )
        }

        return safeException
    }

    return copyWithoutMessage(
        this,
        0,
    )
}

// 순환 원인이나 비정상적으로 긴 체인이 로그 크기를 무한히 늘리지 않도록 제한한다.
private const val MAX_CAUSE_DEPTH = 8
