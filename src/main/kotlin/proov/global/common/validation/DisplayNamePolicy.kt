package proov.global.common.validation

import java.text.Normalizer

// 닉네임·모임 이름·공약 제목에 공통인 표시 이름 규칙이다. DB 조회나 닉네임 중복 확인은 하지 않는다.
object DisplayNamePolicy {
    const val MIN_LENGTH = 1
    const val MAX_LENGTH = 15
    const val MAX_RAW_LENGTH = 100
    const val MAX_STORAGE_LENGTH = 120

    // 같은 글자의 한글 조합을 NFC로 맞추고, 앞뒤 공백 제거와 연속 공백 축약을 함께 적용한다.
    fun normalize(
        value: String,
    ): String {
        return Normalizer.normalize(
            value.trim().replace(WHITESPACE, " "),
            Normalizer.Form.NFC,
        )
    }

    // 화면의 한 글자는 여러 코드 포인트일 수 있어 표시 길이와 DB 저장 한도를 따로 확인한다.
    fun hasValidLength(
        normalizedValue: String,
    ): Boolean {
        val displayLength = GRAPHEME.findAll(normalizedValue).take(MAX_LENGTH + 1).count()

        if (displayLength !in MIN_LENGTH..MAX_LENGTH) {
            return false
        }

        return normalizedValue.codePointCount(0, normalizedValue.length) <= MAX_STORAGE_LENGTH
    }

    // 기본 이모지와 숫자·#·*의 키캡 조합은 막되, ♥·© 같은 일반 텍스트 기호는 허용한다.
    // isExtendedPictographic까지 적용하면 이 일반 기호도 함께 거절되므로 사용하지 않는다.
    fun containsEmoji(
        value: String,
    ): Boolean {
        return value.codePoints().anyMatch {
            Character.isEmojiPresentation(it) || it == COMBINING_ENCLOSING_KEYCAP
        }
    }

    // 보이지 않는 문자를 정규화로 숨기지 않도록 원문을 검사한다.
    fun containsInvalidCharacters(
        value: String,
    ): Boolean {
        return INVALID_CHARACTERS.containsMatchIn(value) || !VISIBLE_CHARACTER.containsMatchIn(value)
    }

    // 요청 애너테이션도 엔티티와 같은 공백·길이·문자 규칙을 사용한다.
    fun isValid(
        value: String?,
        normalized: Boolean = false,
    ): Boolean {
        // 원문 길이 제한은 입력에만 적용한다. NFC 변환 뒤 길어진 저장 값은 코드 포인트 상한으로 검사한다.
        if (value == null || (!normalized && value.length > MAX_RAW_LENGTH)) {
            return false
        }

        val normalizedValue = if (normalized) {
            value
        } else {
            normalize(value)
        }

        if (!hasValidLength(normalizedValue)) {
            return false
        }

        if (containsEmoji(normalizedValue)) {
            return false
        }

        return !containsInvalidCharacters(value)
    }

    // U+20E3은 키캡의 테두리를 합치는 문자다. 숫자 자체는 이모지가 아니므로 이 조합도 확인한다.
    private const val COMBINING_ENCLOSING_KEYCAP = 0x20E3

    // \X는 결합 문자까지 포함한 화면 글자 하나를 찾는다. String.length의 UTF-16 길이와 다르다.
    private val GRAPHEME = Regex("\\X")

    // Unicode 구분 공백과 일반 공백을 하나로 합친다. 금지 문자는 원문 검사에서 별도로 거절한다.
    private val WHITESPACE = Regex("[\\p{Z}\\s]+")

    // \p{C}는 제어·서식·서로게이트·사용자 정의·미할당 범주다. 그 밖의 비가시 채움 문자와
    // 이모지 선택자도 막아, 빈 이름이나 보이지 않는 문자를 덧붙인 중복 회피를 방지한다.
    private val INVALID_CHARACTERS = Regex("[\\p{C}\\u034F\\u115F-\\u1160\\u17B4-\\u17B5\\u180B-\\u180F\\u2800\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]")

    // L=문자, N=숫자, P=문장 부호, S=기호 중 적어도 하나가 있어야 보이는 이름으로 인정한다.
    private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
}
