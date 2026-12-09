package proov.global.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

// 일반 문자열 길이와 화면에 보이는 글자 수가 달라 이모지 조합만 별도로 센다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [DisplayNameValidator::class])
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
        // 화면 글자 수와 DB 저장 길이는 다르므로 두 한도를 함께 확인한다.
        if (value.isNullOrBlank()) {
            return false
        }

        val trimmedValue = value.trim()

        return GRAPHEME.findAll(trimmedValue).take(MAX_DISPLAY_LENGTH + 1).count() in MIN_DISPLAY_LENGTH..MAX_DISPLAY_LENGTH &&
            value.codePointCount(
                0,
                value.length,
            ) <= MAX_STORAGE_LENGTH &&
            !INVALID_CHARACTERS.containsMatchIn(value) && VISIBLE_CHARACTER.containsMatchIn(trimmedValue)
    }

    companion object {
        const val MIN_DISPLAY_LENGTH = 1
        const val MAX_DISPLAY_LENGTH = 15
        private const val MAX_STORAGE_LENGTH = 120
        private val GRAPHEME = Regex("\\X")
        private val INVALID_CHARACTERS = Regex("[\\p{Cc}\\p{Cs}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
