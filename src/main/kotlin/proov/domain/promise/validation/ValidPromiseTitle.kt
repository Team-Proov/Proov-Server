package proov.domain.promise.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import proov.domain.promise.entity.Promise
import kotlin.reflect.KClass

// 공약 제목의 iOS 입력 규칙을 요청과 엔티티 저장에서 동일하게 검사한다.
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [PromiseTitleValidator::class])
annotation class ValidPromiseTitle(
    val message: String = "공약 제목은 공백 정리 후 1자 이상 15자까지이며 이모지는 사용할 수 없습니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class PromiseTitleValidator : ConstraintValidator<ValidPromiseTitle, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        // 빈 값과 보이지 않는 제어 문자는 정규화로 숨기지 않고 입력 오류로 처리한다.
        if (value.isNullOrBlank() || INVALID_CHARACTERS.containsMatchIn(value)) {
            return false
        }

        // 비정상적으로 큰 원문은 공백 정리와 유니코드 정규화 전에 거절한다.
        if (value.codePointCount(0, value.length) > Promise.MAX_TITLE_STORAGE_LENGTH) {
            return false
        }

        val normalizedTitle = Promise.normalizeTitle(value)
        val displayLength = GRAPHEME.findAll(normalizedTitle).take(MAX_DISPLAY_LENGTH + 1).count()

        // 화면 글자 수와 DB의 코드 포인트 길이를 함께 확인한다.
        if (displayLength !in MIN_DISPLAY_LENGTH..MAX_DISPLAY_LENGTH ||
            normalizedTitle.codePointCount(0, normalizedTitle.length) > Promise.MAX_TITLE_STORAGE_LENGTH ||
            !VISIBLE_CHARACTER.containsMatchIn(normalizedTitle)
        ) {
            return false
        }

        return normalizedTitle.codePoints().noneMatch {
            Character.isEmojiPresentation(it) || Character.isExtendedPictographic(it) || it == 0x20E3
        }
    }

    companion object {
        const val MIN_DISPLAY_LENGTH = 1
        const val MAX_DISPLAY_LENGTH = 15
        private val GRAPHEME = Regex("\\X")
        private val INVALID_CHARACTERS = Regex("[\\p{C}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
