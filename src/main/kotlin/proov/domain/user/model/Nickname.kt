package proov.domain.user.model

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.text.Normalizer
import java.util.Locale
import java.util.regex.Pattern

class Nickname private constructor(
    val value: String,
    val comparisonKey: String,
) {
    companion object {
        const val MAX_LENGTH = 15
        private val whitespace = Regex("[\\p{Z}\\s]+")
        private val grapheme = Pattern.compile("\\X")
        private val invisibleComparisonCharacters = Regex("[\\p{Cf}\\uFE00-\\uFE0F]")
        private val forbiddenCharacters = Regex("[\\p{Cc}\\p{Cs}\\p{Co}\\u202A-\\u202E\\u2066-\\u2069\\u200B\\uFEFF\\u115F\\u1160\\u3164\\uFFA0\\u2800]")
        private val blockedWords = setOf("proov", "admin", "administrator", "운영자", "관리자", "시발", "씨발", "병신", "개새끼", "지랄", "좆")

        fun of(
            rawNickname: String,
        ): Nickname {
            val normalizedNickname = Normalizer.normalize(rawNickname, Normalizer.Form.NFC)
                .trim().replace(whitespace, " ")
            // 화면에서 보이는 글자 단위로 세어 조합형 한글·이모지가 불리하게 계산되지 않게 한다.
            val matcher = grapheme.matcher(normalizedNickname)
            var characterCount = 0
            while (matcher.find() && characterCount <= MAX_LENGTH) characterCount++
            if (characterCount !in 1..MAX_LENGTH || normalizedNickname.length > 120) {
                throw CustomException(ErrorCode.NICKNAME_LENGTH)
            }
            if (forbiddenCharacters.containsMatchIn(normalizedNickname)) {
                throw CustomException(ErrorCode.NICKNAME_INVALID_CHAR)
            }
            // 표기만 다른 중복과 공백을 끼운 운영자 사칭을 방지한다.
            val comparisonKey = Normalizer.normalize(normalizedNickname, Normalizer.Form.NFKC)
                .lowercase(Locale.ROOT).replace(invisibleComparisonCharacters, "")
            val compactNickname = comparisonKey.replace(" ", "")
            // ZWJ와 변형 선택자는 이모지 안에서 허용하지만 그 문자만으로 빈 이름을 만들 수는 없다.
            if (compactNickname.isBlank() || compactNickname.codePoints().allMatch { codePoint ->
                Character.getType(codePoint) in setOf(Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt())
            }) {
                throw CustomException(ErrorCode.NICKNAME_INVALID_CHAR)
            }
            if (blockedWords.any(compactNickname::contains)) throw CustomException(ErrorCode.NICKNAME_BLOCKED)
            return Nickname(normalizedNickname, comparisonKey)
        }
    }
}
