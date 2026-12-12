package proov.domain.group.policy

import java.util.Locale

// 코드 발급기와 현재 코드, 발급 이력 엔티티가 같은 8자리 형식을 사용하게 한다.
object InviteCodePolicy {
    const val LENGTH = 8
    const val MAX_INPUT_LENGTH = 255
    const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    const val PATTERN = "[$ALPHABET]{$LENGTH}"
    private val format = Regex(PATTERN)
    private val inputFormat = Regex("[0-9A-Za-z]{$LENGTH}")

    // 앞뒤 공백을 제거한 입력에 ASCII 영문과 숫자만 허용한 뒤 대문자로 변환한다.
    fun normalizeInput(
        code: String,
    ): String? {
        val trimmedCode = code.trim()

        // 대문자 변환으로 다른 유니코드 문자가 실제 코드와 같아지는 것을 막는다.
        if (!inputFormat.matches(trimmedCode)) {
            return null
        }

        return trimmedCode.uppercase(Locale.ROOT)
    }

    // 저장하거나 교체하는 코드는 이미 영문 대문자와 숫자 8자리여야 한다.
    fun requireValid(
        code: String,
    ): String {
        require(format.matches(code)) { "초대 코드는 영문 대문자와 숫자로 구성된 8자리여야 합니다." }

        return code
    }
}
