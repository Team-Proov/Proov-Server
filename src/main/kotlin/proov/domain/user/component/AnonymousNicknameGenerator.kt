package proov.domain.user.component

import kotlin.random.Random

// 소셜 프로필이나 회원 식별자와 무관하게 앱의 익명 프로필에 표시할 이름을 만든다.
internal object AnonymousNicknameGenerator {
    private val adjectives = listOf("다정한", "씩씩한", "든든한", "용감한", "꾸준한", "차분한", "유쾌한", "활기찬")
    private val animals = listOf("수달", "토끼", "판다", "고래", "해달", "여우", "다람쥐", "펭귄")
    private const val WORD_PAIR_CANDIDATES = 4

    fun generateCandidates(): List<String> {
        // 짧은 이름을 우선 제안하고, 흔한 조합이 먼저 쓰이면 숫자가 붙은 후보로 넘어간다.
        val names = List(WORD_PAIR_CANDIDATES) { "${adjectives.random()} ${animals.random()}" }

        return names + names.map { name -> "$name${Random.nextInt(100_000, 1_000_000)}" }
    }
}
