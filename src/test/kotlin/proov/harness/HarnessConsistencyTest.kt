package proov.harness

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.readText

class HarnessConsistencyTest :
    FunSpec({
        test("두 도구가 한 곳의 공통 작업 규칙을 읽는다") {
            Path.of("CLAUDE.md").readText().trim() shouldBe "@AGENTS.md"
            Path.of("AGENTS.md").fileSize() shouldBeInRange (1L..16 * 1024L)
        }
    })
