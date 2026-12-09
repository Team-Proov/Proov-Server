package proov.domain.group.model

// 수동 입력에서 혼동하기 쉬운 I, L, O, U를 제외한다.
object GroupInviteCode {
    const val LENGTH = 8
    const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val PATTERN = "[$ALPHABET]{$LENGTH}"
}
