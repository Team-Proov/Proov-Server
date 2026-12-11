package proov.global.common.validation

import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext

class EnumValidator : ConstraintValidator<ValidEnum, String> {
    private lateinit var enumNames: List<String>

    override fun initialize(
        annotation: ValidEnum,
    ) {
        enumNames = annotation.enumClass.java.enumConstants.map { it.name }
    }

    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        // null의 허용 여부는 @NotBlank가 결정하고, 여기서는 입력된 이름만 검증한다.
        return value == null || enumNames.any {
            it.equals(
                value,
                ignoreCase = true,
            )
        }
    }
}
