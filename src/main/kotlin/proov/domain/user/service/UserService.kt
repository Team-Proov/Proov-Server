package proov.domain.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.text.Normalizer
import java.util.Locale

@Service
class UserService(
    private val userRepository: UserRepository,
) {
    @Transactional
    fun register(
        socialProvider: SocialProvider,
        socialId: String,
        nickname: String,
    ): User {
        // 중복 조회와 같은 보정 및 검증을 거친 값만 회원에 저장한다.
        val normalizedNickname = normalizeAndValidateNickname(nickname)
        if (userRepository.findBySocialProviderAndSocialId(socialProvider, socialId) != null) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }

        // INSERT를 먼저 보내 같은 소셜 계정이나 닉네임의 동시 가입을 DB 유니크 제약으로 거절한다.
        // flush는 커밋이 아니므로, 이후 토큰 발급이 실패하면 회원 생성도 함께 롤백된다.
        return userRepository.saveAndFlush(
            User.create(
                socialProvider = socialProvider,
                socialId = socialId,
                nickname = normalizedNickname,
                nicknameKey = createNicknameComparisonKey(normalizedNickname),
            ),
        )
    }

    @Transactional(readOnly = true)
    fun getById(
        userId: String,
    ): User {
        return userRepository.findById(userId).orElseThrow { CustomException(ErrorCode.UNAUTHORIZED) }
    }

    @Transactional(readOnly = true)
    fun isNicknameAvailable(
        nickname: String,
    ): Boolean {
        return !userRepository.existsByNicknameKey(createNicknameComparisonKey(normalizeAndValidateNickname(nickname)))
    }

    private fun normalizeAndValidateNickname(
        nickname: String,
    ): String {
        // 앞뒤 공백과 중간 연속 공백을 먼저 정리해야 길이와 중복 검사가 같은 값을 기준으로 한다.
        val normalizedNickname = Normalizer.normalize(nickname.trim().replace(WHITESPACE, " "), Normalizer.Form.NFC)
        val nicknameLength = normalizedNickname.codePointCount(0, normalizedNickname.length)
        if (nicknameLength !in User.MIN_NICKNAME_LENGTH..User.MAX_NICKNAME_LENGTH) throw CustomException(ErrorCode.NICKNAME_LENGTH)

        // 숫자와 #, * 같은 특수문자를 Emoji 속성만으로 오인하지 않고 그림 이모지와 키캡 조합을 거절한다.
        if (normalizedNickname.codePoints().anyMatch { Character.isEmojiPresentation(it) || Character.isExtendedPictographic(it) || it == 0x20E3 }) {
            throw CustomException(ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED)
        }
        if (UNSAFE_CHARACTERS.containsMatchIn(normalizedNickname) || !VISIBLE_CHARACTER.containsMatchIn(normalizedNickname)) {
            throw CustomException(ErrorCode.NICKNAME_INVALID_CHAR)
        }

        return normalizedNickname
    }

    private fun createNicknameComparisonKey(
        nickname: String,
    ): String {
        return Normalizer.normalize(nickname, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    }

    companion object {
        private val WHITESPACE = Regex("[\\p{Z}\\s]+")
        private val UNSAFE_CHARACTERS = Regex("[\\p{C}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
