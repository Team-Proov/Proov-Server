package proov.domain.user.component

import kotlin.random.Random
import org.springframework.stereotype.Component

// 가입 화면에 기본으로 채울 익명 닉네임 후보를 만든다. 사용 중인 이름을 거르고 하나를 고르는 일은 회원 서비스가 맡는다.
@Component
class AnonymousNicknameGenerator {
    fun generateCandidates(): List<String> {
        // 짧은 이름을 앞에 두어 먼저 추천하고, 그 이름이 이미 쓰였을 때를 대비해 같은 이름에 숫자를 붙인 후보를 뒤에 둔다.
        val wordPairNicknames = List(WORD_PAIR_COUNT) { "${ADJECTIVES.random()} ${ANIMALS.random()}" }
        val numberedNicknames = wordPairNicknames.map { it + Random.nextInt(NUMBER_SUFFIX_FROM, NUMBER_SUFFIX_UNTIL) }

        return wordPairNicknames + numberedNicknames
    }

    companion object {
        // 가장 긴 조합인 7자에 숫자 6자리를 붙여도 닉네임 최대 길이 15자를 넘지 않는다.
        private val ADJECTIVES = listOf("다정한", "씩씩한", "든든한", "용감한", "꾸준한", "차분한", "유쾌한", "활기찬")
        private val ANIMALS = listOf("수달", "토끼", "판다", "고래", "해달", "여우", "다람쥐", "펭귄")
        private const val WORD_PAIR_COUNT = 4
        private const val NUMBER_SUFFIX_FROM = 100_000
        private const val NUMBER_SUFFIX_UNTIL = 1_000_000
    }
}
