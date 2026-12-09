package proov.domain.group.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.ReportAsSingleViolation
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import proov.domain.group.entity.Group
import kotlin.reflect.KClass

// 모임 이름은 공약 제목과 달리 이모지를 허용하지 않으므로 별도 입력 규칙으로 검증한다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [GroupNameValidator::class])
@NotBlank
@Pattern(regexp = "[^\\p{Cc}\\p{Cs}]*")
@ReportAsSingleViolation
annotation class ValidGroupName(
    val message: String = "모임 이름은 공백 정리 후 1자 이상 15자까지이며 이모지는 사용할 수 없습니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class GroupNameValidator : ConstraintValidator<ValidGroupName, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        if (value == null) {
            return true
        }

        // 저장할 때와 같은 값으로 길이를 세어 공백 보정 전후의 검증 결과가 달라지지 않게 한다.
        val normalizedName = Group.normalizeName(value)
        val length = GRAPHEME.findAll(normalizedName).take(Group.MAX_NAME_LENGTH + 1).count()
        if (length !in Group.MIN_NAME_LENGTH..Group.MAX_NAME_LENGTH ||
            normalizedName.codePointCount(0, normalizedName.length) > Group.MAX_NAME_STORAGE_LENGTH ||
            INVALID_CHARACTERS.containsMatchIn(normalizedName) || !VISIBLE_CHARACTER.containsMatchIn(normalizedName)
        ) {
            return false
        }

        return normalizedName.codePoints().noneMatch {
            Character.isEmojiPresentation(it) || Character.isExtendedPictographic(it) || it == 0x20E3
        }
    }

    companion object {
        private val GRAPHEME = Regex("\\X")
        private val INVALID_CHARACTERS = Regex("[\\p{C}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
