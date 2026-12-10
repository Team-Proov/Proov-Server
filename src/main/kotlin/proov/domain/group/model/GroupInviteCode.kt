package proov.domain.group.model

object GroupInviteCode {
    const val LENGTH = 8
    const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    const val PATTERN = "[$ALPHABET]{$LENGTH}"
    private val format = Regex(PATTERN)

    fun requireValid(
        code: String,
    ): String {
        require(format.matches(code)) { "초대 코드는 영문 대문자와 숫자로 구성된 8자리여야 합니다." }

        return code
    }
}
