package proov.harness

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.jetbrains.kotlin.K1Deprecation
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParameterList
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

// 타입 분석 없이 PSI 구문 파서만 사용한다. 파서 API 변경은 Kotlin 버전 갱신 시 함께 검증한다.
@OptIn(K1Deprecation::class)
class SourceConventionTest :
    FunSpec({
        val disposable = Disposer.newDisposable()
        val environment = KotlinCoreEnvironment.createForProduction(
            disposable,
            CompilerConfiguration(),
            EnvironmentConfigFiles.JVM_CONFIG_FILES,
        )
        val factory = KtPsiFactory(environment.project, false)

        afterSpec {
            Disposer.dispose(disposable)
        }

        listOf("main", "test").forEach { sourceSet ->
            val testSource = sourceSet == "test"
            val description = if (testSource) {
                "테스트 코드도 선언과 짧은 호출을 읽기 쉽게 배치한다"
            } else {
                "운영 코드가 공통 함수와 선언 배치 규칙을 지킨다"
            }
            test(description) {
                val violations = Files.walk(Path.of("src/$sourceSet/kotlin")).use { paths ->
                    paths.filter { it.extension == "kt" }
                        .sorted()
                        .flatMap { path ->
                            sourceViolations(
                                factory,
                                path.readText(),
                                testSource = testSource,
                            ).stream().map { "$path: $it" }
                        }
                        .toList()
                }

                // 기본 실패 메시지는 목록 앞부분만 보여 준다. 고칠 위치를 한 번에 알 수 있게 전체를 함께 출력한다.
                withClue(violations.joinToString("\n")) {
                    violations shouldBe emptyList()
                }
            }
        }

        test("빌드 스크립트도 패키지 경로를 본문에 적지 않고 import한다") {
            val violations = listOf("build.gradle.kts", "settings.gradle.kts").flatMap { name ->
                buildScriptViolations(factory, name, Path.of(name).readText()).map { "$name: $it" }
            }

            withClue(violations.joinToString("\n")) {
                violations shouldBe emptyList()
            }
        }

        test("빌드 스크립트의 최상위 문장에 적은 패키지 경로와 구문 오류를 거절한다") {
            val qualified = "tasks.withType<org.gradle.api.tasks.testing.Test> { }"
            val imported = """
                import org.gradle.api.tasks.testing.Test

                tasks.withType<Test> { }
            """.trimIndent()

            buildScriptViolations(factory, "build.gradle.kts", qualified) shouldBe listOf("1: 패키지 경로 대신 import 사용")
            buildScriptViolations(factory, "build.gradle.kts", imported) shouldBe emptyList()
            buildScriptViolations(factory, "build.gradle.kts", "plugins {").map { it.substringAfter(": ") } shouldContain "Kotlin 구문 오류"
        }

        test("본문에 패키지 경로까지 적은 이름을 거절하고 import한 이름은 허용한다") {
            val qualified = """
                fun today(): java.time.LocalDate {
                    return java.time.LocalDate.now()
                }
            """.trimIndent()
            val imported = """
                package proov.sample

                import java.time.LocalDate

                fun today(): LocalDate {
                    return LocalDate.now().plusDays(1)
                }
            """.trimIndent()

            sourceViolations(factory, qualified) shouldBe listOf("1: 패키지 경로 대신 import 사용", "2: 패키지 경로 대신 import 사용")
            sourceViolations(factory, imported) shouldBe emptyList()
        }

        test("LF와 CRLF 소스에서 같은 줄의 규칙 위반을 보고한다") {
            val lfSource = """
                fun first(): Int {
                    val value = 1

                    return value
                }

                fun second(): Int {
                    val value = 2
                    return value
                }
            """.trimIndent()
            val crlfSource = lfSource.replace("\n", "\r\n")
            val expected = listOf("9: 마지막 return 앞 빈 줄")

            sourceViolations(factory, lfSource) shouldBe expected
            sourceViolations(factory, crlfSource) shouldBe expected
        }

        test("표현식 함수 본문을 거절한다") {
            sourceViolations(factory, "fun value(): Int = 1").map { it.substringAfter(": ") } shouldContain "블록 본문 사용"
        }

        test("본문 없는 저장소 선언과 프로퍼티 getter는 함수 구현으로 오인하지 않는다") {
            val source = """
            interface Probe {
                fun read(
                    id: String,
                ): String
            }
            class Value {
                val code: String get() = "OK"
            }
            """.trimIndent()

            sourceViolations(factory, source) shouldBe emptyList()
        }

        test("한 줄에 몰린 매개변수와 빈 줄 없이 붙은 애너테이션 필드를 거절한다") {
            sourceViolations(factory, "fun read(id: String, name: String): String { return id }")
                .map { it.substringAfter(": ") } shouldContain "매개변수 개행"
            val source = """
            class Value(
                val first: String,
                @field:NotBlank
                val second: String,
            )
            """.trimIndent()

            sourceViolations(factory, source).map { it.substringAfter(": ") } shouldContain "생성자 프로퍼티 빈 줄"
        }

        test("괄호만 개행하고 두 매개변수를 같은 줄에 쓰는 경우도 거절한다") {
            val source = """
            fun read(
                first: String, second: String,
            ) {}
            """.trimIndent()

            sourceViolations(factory, source).map { it.substringAfter(": ") } shouldContain "매개변수 개행"
        }

        test("함수 선언은 매개변수 하나도 개행하고 일반 호출과 생성자는 한 인자를 한 줄에 허용한다") {
            val source = """
                class Reader(val value: Int) {
                    override fun consume(
                        value: Int,
                    ) { print(value) }
                }
            """.trimIndent()

            sourceViolations(factory, source) shouldBe emptyList()
            sourceViolations(
                factory,
                "override fun consume(value: Int) { print(value) }",
            ).map { it.substringAfter(": ") } shouldContain "매개변수 개행"
        }

        test("일반 생성자 프로퍼티는 연속해서 쓰고 애너테이션이 있는 필드는 따로 묶는다") {
            val source = """
                class Request(
                    @Autowired private val repository: Repository,
                    @Autowired private val clock: Clock,
                    val first: String,
                    val second: String,

                    @field:Size(min = 1, max = 128)
                    val token: String,

                    @field:CodePointLength(min = 15, max = 300)
                    val content: String,
                )
            """.trimIndent()

            sourceViolations(factory, source) shouldBe emptyList()
            val spacedInjections = source.replace("@Autowired private val clock:", "\n    @Autowired private val clock:")
            sourceViolations(
                factory,
                spacedInjections,
                testSource = true,
            ).map { it.substringAfter(": ") } shouldBe listOf("단순 생성자 프로퍼티는 연속 배치")

            val spacedProperties = source.replace("val second:", "\n    val second:")
            sourceViolations(
                factory,
                spacedProperties,
            ).map { it.substringAfter(": ") } shouldContain "단순 생성자 프로퍼티는 연속 배치"
        }

        test("단순 필드 애너테이션과 테이블의 개별 인덱스 및 제약은 각각 한 줄에 쓴다") {
            val source = """
                @Table(
                    uniqueConstraints = [UniqueConstraint(name = "uk_sample", columnNames = ["first", "second"])],
                    indexes = [
                        Index(name = "idx_first", columnList = "first", options = "WHERE first IS NOT NULL"),
                        Index(name = "idx_second", columnList = "second"),
                    ],
                )
                class Model(
                    @Column(nullable = false, length = User.ID_LENGTH, comment = "회원 IDX")
                    val id: String,
                )
            """.trimIndent()

            sourceViolations(factory, source) shouldBe emptyList()
            val packedIndexes = source.replace(Regex("\\s+Index\\("), "Index(")
            sourceViolations(factory, packedIndexes).map { it.substringAfter(": ") } shouldContain "테이블 인덱스와 제약 개행"
            val split = source.replace("name = \"idx_first\", ", "name = \"idx_first\",\n            ")
            sourceViolations(factory, split).map { it.substringAfter(": ") } shouldContain "필드 애너테이션과 개별 제약 한 줄"
            sourceViolations(
                factory,
                "fun create() { Index(name = \"index\", columnList = \"id\") }",
            ).map { it.substringAfter(": ") } shouldContain "호출 인자 개행"
        }

        test("짧은 호출은 단순 위치 인자를 한 줄에 쓸 수 있다") {
            val source = """fun ok(): Reply { return of(HttpStatus.OK, "요청에 성공했습니다.", null) }"""

            sourceViolations(factory, source) shouldBe emptyList()
            sourceViolations(
                factory,
                " ".repeat(120) + source,
            ).map { it.substringAfter(": ") } shouldContain "호출 인자 개행"
            sourceViolations(
                factory,
                "fun create(): Any { return Pair(1, next()) }",
            ).map { it.substringAfter(": ") } shouldContain "호출 인자 개행"
        }

        test("테스트의 짧은 위치 인자와 map 변환은 한 줄로 읽는다") {
            val source = """
                fun sample() {
                    futures.map {
                        it.get(10, TimeUnit.SECONDS)
                    }
                    other.get(
                        10,
                        TimeUnit.SECONDS,
                    )
                }
            """.trimIndent()
            val rules = sourceViolations(
                factory,
                source,
                testSource = true,
            ).map { it.substringAfter(": ") }

            rules shouldContain "짧은 위치 인자 한 줄"
            rules shouldContain "짧은 map 변환 한 줄"
            val compact = "fun sample() { futures.map { it.get(10, TimeUnit.SECONDS) } }"
            sourceViolations(
                factory,
                compact,
                testSource = true,
            ) shouldBe emptyList()
        }

        test("주석이 있거나 줄 길이를 넘기는 호출과 여러 단계의 map은 유지한다") {
            val source = """
                fun sample() {
                    futures.map {
                        val result = it.get(10, TimeUnit.SECONDS)
                        result
                    }
                    other.get(
                        10, // 초 단위 제한
                        TimeUnit.SECONDS,
                    )
                }
            """.trimIndent()
            val longReceiver = "a".repeat(116)
            val longCall = "fun read() {\n    $longReceiver.get(\n        10,\n        TimeUnit.SECONDS,\n    )\n}"

            sourceViolations(
                factory,
                source,
                testSource = true,
            ) shouldBe emptyList()
            sourceViolations(
                factory,
                longCall,
                testSource = true,
            ) shouldBe emptyList()
        }

        test("조건문 중괄호와 마지막 반환의 단계 구분을 확인한다") {
            val source = """
            fun read(): Int {
                if (true) return 1
                val value = 2
                return value
            }
            """.trimIndent()
            val violations = sourceViolations(factory, source).map { it.substringAfter(": ") }

            violations shouldContain "조건문 중괄호"
            violations shouldContain "마지막 return 앞 빈 줄"
        }

        test("팩터리 동반 객체는 인스턴스 메서드 앞에 두고 상수 동반 객체는 뒤에 둘 수 있다") {
            val factoryAfterMethod = """
                class Token {
                    fun consume() {}
                    companion object {
                        fun create(): Token { return Token() }
                    }
                }
            """.trimIndent()
            val constantsAfterMethod = """
                class Token {
                    fun consume() {}
                    companion object { const val SIZE = 2 }
                }
            """.trimIndent()

            sourceViolations(factory, factoryAfterMethod).map { it.substringAfter(": ") } shouldContain "팩터리 동반 객체 배치"
            sourceViolations(factory, constantsAfterMethod) shouldBe emptyList()
        }

        test("공개 메서드보다 앞에 놓인 private 보조 메서드를 거절한다") {
            val source = """
            class Probe {
                private fun helper() {}
                fun execute() {}
            }
            """.trimIndent()

            sourceViolations(factory, source).map { it.substringAfter(": ") } shouldContain "private 보조 메서드는 아래에 배치"
        }
    })

private fun sourceViolations(
    factory: KtPsiFactory,
    sourceText: String,
    testSource: Boolean = false,
): List<String> {
    // PSI의 오프셋과 줄 번호 계산에 동일한 LF 기준 텍스트를 사용한다.
    val source = sourceText.replace("\r\n", "\n")
    val file = factory.createFile(source)
    val violations = mutableListOf<String>()

    fun report(
        offset: Int,
        rule: String,
    ) {
        val line = source.take(offset).count { it == '\n' } + 1
        violations.add("$line: $rule")
    }

    for (constructor in PsiTreeUtil.collectElementsOfType(file, KtPrimaryConstructor::class.java)) {
        for ((previous, next) in constructor.valueParameters.zipWithNext()) {
            val previousInjected = previous.isInlineAutowiredDependency()
            val nextInjected = next.isInlineAutowiredDependency()
            if (!previous.hasValOrVar() || !next.hasValOrVar()) {
                continue
            }

            val gap = source.substring(previous.textRange.endOffset, next.textRange.startOffset)
            val hasBlankLine = Regex("\\n[ \\t]*\\n").containsMatchIn(gap)
            val plainPair = (previous.annotationEntries.isEmpty() || previousInjected) &&
                (next.annotationEntries.isEmpty() || nextInjected) &&
                '\n' !in previous.text && '\n' !in next.text
            if (plainPair && hasBlankLine && gap.all { it.isWhitespace() || it == ',' }) {
                report(next.textOffset, "단순 생성자 프로퍼티는 연속 배치")
            } else if (!plainPair && !hasBlankLine) {
                report(next.textOffset, "생성자 프로퍼티 빈 줄")
            }
        }
    }

    fun onSeparateLines(
        list: PsiElement,
        items: List<PsiElement>,
    ): Boolean {
        var end = list.textRange.startOffset
        for (item in items) {
            if ('\n' !in source.substring(end, item.textRange.startOffset)) {
                return false
            }
            end = item.textRange.endOffset
        }

        return '\n' in source.substring(end, list.textRange.endOffset)
    }

    PsiTreeUtil.collectElementsOfType(
        file,
        PsiErrorElement::class.java,
    ).forEach {
        report(it.textOffset, "Kotlin 구문 오류")
    }

    violations.addAll(fullyQualifiedNameViolations(file, source))

    val productionFunctions = if (testSource) emptyList() else PsiTreeUtil.collectElementsOfType(file, KtNamedFunction::class.java)
    productionFunctions.forEach { function ->
        if (function.bodyExpression != null && !function.hasBlockBody()) {
            report(function.textOffset, "블록 본문 사용")
        }

        val statements = (function.bodyExpression as? KtBlockExpression)?.statements.orEmpty()
        if (statements.size > 1 && statements.last() is KtReturnExpression) {
            val gap = source.substring(
                statements[statements.lastIndex - 1].textRange.endOffset,
                statements.last().textOffset,
            )
            if (!Regex("\\n[ \\t]*\\n").containsMatchIn(gap)) {
                report(
                    statements.last().textOffset,
                    "마지막 return 앞 빈 줄",
                )
            }
        }
    }

    PsiTreeUtil.collectElementsOfType(
        file,
        KtParameterList::class.java,
    ).forEach { parameters ->
        if (parameters.parent is KtNamedFunction || parameters.parent is KtPrimaryConstructor) {
            val minimumForLineBreaks = if (parameters.parent is KtNamedFunction) 1 else 2
            if (parameters.parameters.size >= minimumForLineBreaks && !onSeparateLines(parameters, parameters.parameters)) {
                report(parameters.textOffset, "매개변수 개행")
            }

        }
    }

    PsiTreeUtil.collectElementsOfType(
        file,
        KtValueArgumentList::class.java,
    ).forEach { arguments ->
        val parent = arguments.parent
        if (PsiTreeUtil.getParentOfType(arguments, KtStringTemplateExpression::class.java) != null ||
            hasKotlinComment(arguments.text)
        ) {
            return@forEach
        }
        val isCompactField = parent is KtAnnotationEntry && parent.shortName?.asString() in setOf("Size", "CodePointLength", "Column")
        val isTableConstraint = parent is KtCallExpression &&
            parent.calleeExpression?.text in setOf("Index", "UniqueConstraint") &&
            PsiTreeUtil.getParentOfType(parent, KtAnnotationEntry::class.java)?.shortName?.asString() == "Table"
        if ((isCompactField || isTableConstraint) && arguments.arguments.all { isSimpleMetadataValue(it.getArgumentExpression()) }) {
            if ('\n' in arguments.text) {
                report(arguments.textOffset, "필드 애너테이션과 개별 제약 한 줄")
            }
        } else if (parent is KtCallExpression && arguments.arguments.size >= 2 &&
            PsiTreeUtil.getParentOfType(arguments, KtAnnotationEntry::class.java) == null &&
            isShortPositionalCall(source, arguments)
        ) {
            if (testSource && '\n' in arguments.text) {
                report(arguments.textOffset, "짧은 위치 인자 한 줄")
            }
        } else if (!testSource && (parent is KtCallExpression || parent is KtAnnotationEntry) &&
            arguments.arguments.size >= 2 && !onSeparateLines(arguments, arguments.arguments)
        ) {

            report(arguments.textOffset, "호출 인자 개행")
        }
    }

    PsiTreeUtil.collectElementsOfType(
        file,
        KtCollectionLiteralExpression::class.java,
    ).forEach { entries ->
        val argumentName = (entries.parent as? KtValueArgument)?.getArgumentName()?.asName?.asString()
        if (entries.innerExpressions.size >= 2 && argumentName in setOf("indexes", "uniqueConstraints") &&
            PsiTreeUtil.getParentOfType(entries, KtAnnotationEntry::class.java)?.shortName?.asString() == "Table" &&
            !onSeparateLines(entries, entries.innerExpressions)
        ) {
            report(entries.textOffset, "테이블 인덱스와 제약 개행")
        }
    }

    if (testSource) {
        for (lambda in PsiTreeUtil.collectElementsOfType(file, KtLambdaExpression::class.java)) {
            if (isShortMapProjection(source, lambda)) {
                report(lambda.textOffset, "짧은 map 변환 한 줄")
            }
        }

        return violations
    }

    PsiTreeUtil.collectElementsOfType(
        file,
        KtIfExpression::class.java,
    ).forEach { branch ->
        val then = branch.then
        val otherwise = branch.`else`
        if ((then != null && then !is KtBlockExpression) ||
            (otherwise != null && otherwise !is KtBlockExpression && otherwise !is KtIfExpression)
        ) {
            report(branch.textOffset, "조건문 중괄호")
        }
    }

    PsiTreeUtil.collectElementsOfType(
        file,
        KtClassBody::class.java,
    ).forEach { body ->
        val methods = body.declarations.filterIsInstance<KtNamedFunction>()
        val firstMethod = methods.firstOrNull()
        val ownerName = (body.parent as? KtClassOrObject)?.name
        if (firstMethod != null && ownerName != null) {
            val companion = body.declarations.filterIsInstance<KtObjectDeclaration>().firstOrNull { it.isCompanion() }
            val hasFactory = companion?.declarations?.filterIsInstance<KtNamedFunction>()?.any { method ->
                method.typeReference?.text?.substringBefore('<')?.removeSuffix("?")?.substringAfterLast('.') == ownerName
            } == true
            if (companion != null && hasFactory &&
                (companion.textOffset > firstMethod.textOffset || body.declarations.filterIsInstance<KtProperty>().any { it.textOffset > companion.textOffset })
            ) {
                report(companion.textOffset, "팩터리 동반 객체 배치")
            }
        }

        var privateSeen = false
        methods.forEach { function ->
            if (function.hasModifier(KtTokens.PRIVATE_KEYWORD)) {
                privateSeen = true
            } else if (privateSeen) {
                report(function.textOffset, "private 보조 메서드는 아래에 배치")
            }
        }
    }

    return violations
}

// 빌드 스크립트의 구문 오류와 패키지 경로를 찾는다. 빌드 스크립트 검사에서 쓴다.
// 파일 이름이 .kts로 끝나야 파서가 스크립트로 읽어 최상위 문장까지 구문 트리에 담는다.
private fun buildScriptViolations(
    factory: KtPsiFactory,
    fileName: String,
    sourceText: String,
): List<String> {
    require(fileName.endsWith(".kts")) { "빌드 스크립트 이름은 .kts로 끝나야 한다: $fileName" }
    val source = sourceText.replace("\r\n", "\n")
    val file = factory.createFile(fileName, source)
    val syntaxErrors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java).map { error ->
        "${source.take(error.textOffset).count { it == '\n' } + 1}: Kotlin 구문 오류"
    }

    return syntaxErrors + fullyQualifiedNameViolations(file, source)
}

// import와 package 선언 밖에서 java.time.LocalDate처럼 패키지 경로까지 적은 타입과 식을 찾는다.
// 운영 코드, 테스트 코드와 빌드 스크립트에 같은 기준을 쓴다.
private fun fullyQualifiedNameViolations(
    file: KtFile,
    source: String,
): List<String> {
    val qualifiedName = Regex("^(java|javax|jakarta|kotlin|org|com|io|proov)(\\.[a-z][A-Za-z0-9_]*)+\\.[A-Z]")

    // 점으로 이어진 식과 타입은 안쪽 조각마다 요소가 생긴다. 가장 바깥 요소만 확인해 한 번만 보고한다.
    val qualifiedExpressions = PsiTreeUtil.collectElementsOfType(file, KtDotQualifiedExpression::class.java).filter { expression ->
        expression.parent !is KtDotQualifiedExpression &&
            PsiTreeUtil.getParentOfType(expression, KtImportDirective::class.java) == null &&
            PsiTreeUtil.getParentOfType(expression, KtPackageDirective::class.java) == null
    }
    val qualifiedTypes = PsiTreeUtil.collectElementsOfType(file, KtUserType::class.java).filter { it.parent !is KtUserType }

    return (qualifiedTypes + qualifiedExpressions).filter { qualifiedName.containsMatchIn(it.text) }
        .map { it.textOffset }
        .sorted()
        .map { offset -> "${source.take(offset).count { it == '\n' } + 1}: 패키지 경로 대신 import 사용" }
}

private fun KtParameter.isInlineAutowiredDependency(): Boolean {
    return !isMutable && hasModifier(KtTokens.PRIVATE_KEYWORD) && hasValOrVar() &&
        annotationEntries.singleOrNull()?.text == "@Autowired" && '\n' !in text
}

private fun isShortPositionalCall(
    source: String,
    arguments: KtValueArgumentList,
): Boolean {
    if (!arguments.arguments.all { !it.isNamed() && !it.isSpread && isSimpleValue(it.getArgumentExpression()) }) {
        return false
    }

    val compact = arguments.arguments.joinToString(", ", "(", ")") { it.text }

    return fitsOnOneLine(source, arguments, compact)
}

private fun isShortMapProjection(
    source: String,
    lambda: KtLambdaExpression,
): Boolean {
    if ('\n' !in lambda.text || lambda.functionLiteral.arrow != null) {
        return false
    }
    val lambdaArgument = lambda.parent as? KtLambdaArgument ?: return false
    val call = lambdaArgument.parent as? KtCallExpression ?: return false
    if (call.calleeExpression?.text != "map") {
        return false
    }

    val statement = lambda.bodyExpression?.statements?.singleOrNull() as? KtDotQualifiedExpression ?: return false
    if (statement.receiverExpression.text != "it") {
        return false
    }
    val selector = statement.selectorExpression
    val simpleSelector = selector is KtNameReferenceExpression || selector is KtCallExpression &&
        selector.lambdaArguments.isEmpty() && selector.valueArguments.all {
            !it.isNamed() && !it.isSpread && isSimpleValue(it.getArgumentExpression())
        }

    return simpleSelector && fitsOnOneLine(source, lambda, "{ " + statement.text + " }")
}

private fun hasKotlinComment(
    text: String,
): Boolean {
    if ("//" !in text && "/*" !in text) {
        return false
    }

    val lexer = KotlinLexer()
    lexer.start(text)
    while (lexer.tokenType != null) {
        if (KtTokens.COMMENTS.contains(lexer.tokenType)) {
            return true
        }
        lexer.advance()
    }

    return false
}

private fun fitsOnOneLine(
    source: String,
    element: PsiElement,
    compact: String,
): Boolean {
    if ('\n' in compact || hasKotlinComment(element.text)) {
        return false
    }

    val start = element.textRange.startOffset
    val end = element.textRange.endOffset
    val lineStart = source.lastIndexOf('\n', start - 1) + 1
    val nextLine = source.indexOf('\n', end)
    val lineEnd = if (nextLine == -1) source.length else nextLine

    return start - lineStart + compact.length + lineEnd - end <= 120
}

private fun isSimpleMetadataValue(
    value: KtExpression?,
): Boolean {
    if (value is KtCollectionLiteralExpression) {
        return value.innerExpressions.all { it is KtStringTemplateExpression && isSimpleValue(it) }
    }

    return isSimpleValue(value)
}

private fun isSimpleValue(
    value: KtExpression?,
): Boolean {
    return when (value) {
        is KtConstantExpression, is KtNameReferenceExpression -> true
        is KtStringTemplateExpression -> value.entries.none { it is KtStringTemplateEntryWithExpression }
        is KtDotQualifiedExpression -> isSimpleValue(value.receiverExpression) && value.selectorExpression is KtNameReferenceExpression
        else -> false
    }
}
