package proov.domain.group.policy

// 테이블이나 엔티티가 아니라 초대 코드의 길이·문자 구성·검증을 공유하는 도메인 규칙이다.
// 코드 발급기와 현재 코드·발급 이력 엔티티가 같은 8자리 형식을 사용하게 한다.
object GroupInviteCodePolicy {
    const val LENGTH = 8
    const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    const val PATTERN = "[$ALPHABET]{$LENGTH}"
    private val format = Regex(PATTERN)

    // 코드가 잘못되면 생성·교체를 즉시 중단한다. DB 조회나 발급 이력 저장은 하지 않는다.
    fun requireValid(
        code: String,
    ): String {
        require(format.matches(code)) { "초대 코드는 영문 대문자와 숫자로 구성된 8자리여야 합니다." }

        return code
    }
}
