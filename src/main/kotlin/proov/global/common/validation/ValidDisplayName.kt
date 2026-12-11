package proov.global.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [DisplayNameValidator::class])
annotation class ValidDisplayName(
    val message: String = "이름은 공백 정리 후 1자 이상 15자까지이며 이모지는 사용할 수 없습니다.",
    val normalized: Boolean = false,
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class DisplayNameValidator : ConstraintValidator<ValidDisplayName, String> {
    private var normalized = false

    override fun initialize(
        constraintAnnotation: ValidDisplayName,
    ) {
        normalized = constraintAnnotation.normalized
    }

    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        return DisplayNamePolicy.isValid(value, normalized)
    }
}
