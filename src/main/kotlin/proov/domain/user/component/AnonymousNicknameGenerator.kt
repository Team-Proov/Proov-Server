package proov.domain.user.component

import kotlin.random.Random
import org.springframework.stereotype.Component

// 가입 화면에 기본으로 채울 익명 닉네임 후보를 만든다. 사용 중인 이름을 거르고 하나를 고르는 일은 회원 서비스가 맡는다.
// 낱말 목록은 실행 중에 바꿀 일이 없어 DB 대신 코드에서 버전 관리하고, 후보를 만들 때 DB를 읽지 않는다.
@Component
class AnonymousNicknameGenerator {
    // "형용사 색 동물" 이름을 앞에 두어 먼저 추천하고, 모두 쓰였을 때를 대비해 1~99를 붙인 이름을 뒤에 둔다.
    // 숫자는 띄우지 않아, 프로필 기본 이미지에 쓰는 마지막 단어의 첫 글자가 동물 이름으로 남는다.
    fun generateCandidates(): List<String> {
        val wordNicknames = List(CANDIDATE_COUNT) { "${ADJECTIVES.random()} ${COLORS.random()} ${ANIMALS.random()}" }
        val numberedNicknames = wordNicknames.map {
            it + Random.nextInt(
                MIN_NUMBER,
                MAX_NUMBER + 1,
            )
        }

        return wordNicknames + numberedNicknames
    }

    companion object {
        // 형용사 4자, 색 3자, 동물 3자를 넘기지 않아야 공백 2개와 숫자 2자리를 더해도 닉네임 최대 길이 15자 안에 든다.
        private val ADJECTIVES = listOf(
            "성실한",
            "다정한",
            "씩씩한",
            "든든한",
            "용감한",
            "꾸준한",
            "차분한",
            "유쾌한",
            "활기찬",
            "상냥한",
            "명랑한",
            "느긋한",
            "영리한",
            "침착한",
            "당당한",
            "솔직한",
            "친절한",
            "귀여운",
            "즐거운",
            "따뜻한",
            "부지런한",
            "재빠른",
            "슬기로운",
            "산뜻한",
            "포근한",
            "힘찬",
            "행복한",
            "신중한",
            "소중한",
            "빛나는",
        )
        private val COLORS = listOf(
            "하늘색", "분홍색", "노란색", "초록색", "보라색", "주황색", "연두색", "남색", "파란색", "빨간색", "민트색", "하얀색",
        )
        private val ANIMALS = listOf(
            "수달",
            "토끼",
            "판다",
            "고래",
            "해달",
            "여우",
            "다람쥐",
            "펭귄",
            "고양이",
            "강아지",
            "사슴",
            "기린",
            "코알라",
            "햄스터",
            "돌고래",
            "부엉이",
            "올빼미",
            "너구리",
            "두더지",
            "거북이",
            "오리",
            "참새",
            "곰",
            "늑대",
            "사자",
            "호랑이",
            "코끼리",
            "물개",
            "청설모",
            "알파카",
        )
        private const val CANDIDATE_COUNT = 5
        private const val MIN_NUMBER = 1
        private const val MAX_NUMBER = 99
    }
}
