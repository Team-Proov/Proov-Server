package proov.global.common.logging

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SafeLogExceptionTests {
    @Test
    fun preservesTypesAndFramesWithoutSecretMessages() {
        val original = IllegalStateException("access-token-secret", IllegalArgumentException("client-secret"))
        val safeException = original.forSafeLogging()

        assertThat(safeException.message).isEqualTo(IllegalStateException::class.java.name)
        assertThat(safeException.stackTrace).containsExactly(*original.stackTrace)
        assertThat(safeException.cause?.message).isEqualTo(IllegalArgumentException::class.java.name)
        assertThat(safeException.stackTraceToString()).doesNotContain("access-token-secret", "client-secret")
        assertThat(original.message).isEqualTo("access-token-secret")
    }

    @Test
    fun boundsAbnormallyLongCauseChains() {
        var original: Throwable = IllegalStateException("sensitive-detail")
        repeat(30) { original = IllegalStateException("sensitive-detail", original) }

        val safeException = original.forSafeLogging()

        assertThat(generateSequence(safeException) { it.cause }.count()).isEqualTo(9)
        assertThat(safeException.stackTraceToString()).doesNotContain("sensitive-detail")
    }
}
