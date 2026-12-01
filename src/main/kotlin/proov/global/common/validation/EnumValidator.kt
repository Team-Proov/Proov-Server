package proov.global.common.validation

import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext

class EnumValidator : ConstraintValidator<ValidEnum, String> {
    private lateinit var names: List<String>

    override fun initialize(
        annotation: ValidEnum,
    ) {
        names = annotation.enumClass.java.enumConstants.map { it.name }
    }

    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean = value == null || names.any { it.equals(value, ignoreCase = true) }
}
