package proov.global.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.ReportAsSingleViolation
import jakarta.validation.constraints.Size
import kotlin.reflect.KClass

private const val DISPLAY_NAME_MESSAGE = "이름은 공백 정리 후 1자 이상 15자까지이며 이모지는 사용할 수 없습니다."

// 요청 원문에는 표시 규칙과 별도로 정규화 전 입력 길이 상한을 적용한다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Size(max = DisplayNamePolicy.MAX_RAW_LENGTH)
@ValidDisplayNameContent
@ReportAsSingleViolation
@Constraint(validatedBy = [])
annotation class ValidDisplayName(
    val message: String = DISPLAY_NAME_MESSAGE,
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

// 정규화로 길어진 저장 값에도 같은 화면 글자 수와 DB 저장 한도를 적용한다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [DisplayNameValidator::class])
annotation class ValidDisplayNameContent(
    val message: String = DISPLAY_NAME_MESSAGE,
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class DisplayNameValidator : ConstraintValidator<ValidDisplayNameContent, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        return DisplayNamePolicy.isValid(value)
    }
}
