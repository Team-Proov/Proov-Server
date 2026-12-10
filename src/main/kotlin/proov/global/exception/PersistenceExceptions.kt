package proov.global.exception

// Spring이 감싼 저장소 예외에서 실제 원인을 찾아 알려진 제약 충돌만 분류한다.
internal inline fun <reified T : Throwable> Throwable.findCause(): T? {
    return generateSequence(this) { it.cause }.filterIsInstance<T>().firstOrNull()
}
