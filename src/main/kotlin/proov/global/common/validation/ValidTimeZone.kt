package proov.global.common.validation

import jakarta.validation.Constraint
import jakarta.validation.Payload
import kotlin.reflect.KClass

// 요청의 시간대 필드에 붙여 IANA 시간대 이름만 받는다. 검사는 TimeZoneValidator가 한다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [TimeZoneValidator::class])
annotation class ValidTimeZone(
    val message: String = "Asia/Seoul 같은 IANA 시간대 이름이어야 합니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)
