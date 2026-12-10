package proov.domain.user.model

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.text.Normalizer
import java.util.Locale

// 회원에게 표시할 닉네임과 전역 중복 판정에 쓸 키를 같은 원문에서 만든다.
class UserNickname private constructor(
    val value: String,
    val comparisonKey: String,
) {
    companion object {
        const val MIN_LENGTH = 1
        const val MAX_LENGTH = 15
        const val MAX_RAW_LENGTH = 100

        fun of(
            nickname: String,
        ): UserNickname {
            val normalized = normalizeAndValidateNickname(nickname)
            return UserNickname(normalized, createNicknameComparisonKey(normalized))
        }

        internal fun normalizeAndValidateNickname(
            nickname: String,
        ): String {
            // HTTP 밖에서 호출해도 과도한 원문을 정규화하거나 DB 조회에 사용하지 않는다.
            if (nickname.length > MAX_RAW_LENGTH) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            // 앞뒤 공백과 중간 연속 공백을 먼저 정리해야 길이와 중복 검사가 같은 값을 기준으로 한다.
            val normalizedNickname = Normalizer.normalize(
                nickname.trim().replace(WHITESPACE, " "),
                Normalizer.Form.NFC,
            )
            val nicknameLength = normalizedNickname.codePointCount(0, normalizedNickname.length)
            if (nicknameLength !in MIN_LENGTH..MAX_LENGTH) {
                throw CustomException(ErrorCode.NICKNAME_LENGTH)
            }

            // 기본 이모지와 키캡은 거절하되 ♥, © 같은 텍스트 기호까지 이모지로 취급하지 않는다.
            if (normalizedNickname.codePoints().anyMatch { Character.isEmojiPresentation(it) || it == 0x20E3 }) {
                throw CustomException(ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED)
            }
            if (UNSAFE_CHARACTERS.containsMatchIn(normalizedNickname) || !VISIBLE_CHARACTER.containsMatchIn(normalizedNickname)) {
                throw CustomException(ErrorCode.NICKNAME_INVALID_CHAR)
            }

            return normalizedNickname
        }

        internal fun createNicknameComparisonKey(
            nickname: String,
        ): String {
            return Normalizer.normalize(nickname, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        }

        private val WHITESPACE = Regex("[\\p{Z}\\s]+")

        // Unicode 15.0 Default_Ignorable 중 C 범주가 아닌 문자와 빈 점자 U+2800도 거절한다.
        // 조용히 제거하면 입력과 표시가 달라지므로, 보이는 이름 뒤에 붙인 경우도 입력 오류로 알린다.
        private val UNSAFE_CHARACTERS = Regex("[\\p{C}\\u034F\\u115F-\\u1160\\u17B4-\\u17B5\\u180B-\\u180F\\u2800\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
