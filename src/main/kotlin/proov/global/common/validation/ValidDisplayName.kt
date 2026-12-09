package proov.global.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.ReportAsSingleViolation
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.hibernate.validator.constraints.CodePointLength
import kotlin.reflect.KClass

// 일반 문자열 길이와 화면에 보이는 글자 수가 달라 이모지 조합만 별도로 센다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [DisplayNameValidator::class])
@NotBlank
@CodePointLength(max = 120)
@Pattern(regexp = "[^\\p{Cc}\\p{Cs}]*")
@ReportAsSingleViolation
annotation class ValidDisplayName(
    val message: String = "이름은 화면 글자 기준 1자 이상 15자까지이며 제어 문자를 사용할 수 없습니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class DisplayNameValidator : ConstraintValidator<ValidDisplayName, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        if (value == null) {
            return true
        }

        val trimmedValue = value.trim()

        return GRAPHEME.findAll(trimmedValue).take(MAX_DISPLAY_LENGTH + 1).count() in MIN_DISPLAY_LENGTH..MAX_DISPLAY_LENGTH &&
            VISIBLE_CHARACTER.containsMatchIn(trimmedValue)
    }

    companion object {
        const val MIN_DISPLAY_LENGTH = 1
        const val MAX_DISPLAY_LENGTH = 15
        private val GRAPHEME = Regex("\\X")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
