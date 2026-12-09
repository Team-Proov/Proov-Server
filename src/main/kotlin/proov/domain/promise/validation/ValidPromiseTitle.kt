package proov.domain.promise.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.ReportAsSingleViolation
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import proov.domain.promise.entity.Promise
import kotlin.reflect.KClass

// 일반 문자열 길이와 화면에 보이는 글자 수가 달라 이모지 조합만 별도로 센다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [PromiseTitleValidator::class])
@NotBlank
@Pattern(regexp = "[^\\p{Cc}\\p{Cs}]*")
@ReportAsSingleViolation
annotation class ValidPromiseTitle(
    val message: String = "공약 제목은 화면 글자 기준 1자 이상 15자까지이며 제어 문자를 사용할 수 없습니다.",

    val groups: Array<KClass<*>> = [],

    val payload: Array<KClass<out Payload>> = [],
)

class PromiseTitleValidator : ConstraintValidator<ValidPromiseTitle, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        if (value == null) {
            return true
        }

        // 과도한 원문은 정규화 전에 거절하고, NFC 보정 후에도 DB 저장 길이를 다시 확인한다.
        if (value.codePointCount(
            0,
            value.length,
        ) > Promise.MAX_TITLE_STORAGE_LENGTH
        ) {
            return false
        }

        val normalizedTitle = Promise.normalizeTitle(value)
        if (normalizedTitle.codePointCount(
            0,
            normalizedTitle.length,
        ) > Promise.MAX_TITLE_STORAGE_LENGTH
        ) {
            return false
        }

        // 가족 이모지처럼 여러 코드 포인트로 구성된 한 글자는 화면 글자 하나로 센다.
        val displayLength = GRAPHEME.findAll(normalizedTitle).take(MAX_DISPLAY_LENGTH + 1).count()
        if (displayLength !in MIN_DISPLAY_LENGTH..MAX_DISPLAY_LENGTH) {
            return false
        }

        return VISIBLE_CHARACTER.containsMatchIn(normalizedTitle)
    }

    companion object {
        const val MIN_DISPLAY_LENGTH = 1
        const val MAX_DISPLAY_LENGTH = 15
        private val GRAPHEME = Regex("\\X")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
