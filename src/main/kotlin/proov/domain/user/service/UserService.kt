package proov.domain.user.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.findCause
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
        if (userRepository.findBySocialProviderAndSocialId(socialProvider, socialId) != null
        ) {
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

    // 기본 REQUIRED 전파로 AuthService가 연 트랜잭션에 참여한다. 별도 트랜잭션을 하나 더 열지 않는다.
    // 회원 행 잠금도 이 메서드 반환 시점이 아닌 바깥 AuthService의 커밋·롤백 시점에 해제된다.
    @Transactional
    fun findBySocialAccountForUpdate(
        socialProvider: SocialProvider,
        socialId: String,
    ): User? {
        return userRepository.findBySocialAccountForUpdate(socialProvider, socialId)
    }

    @Transactional(readOnly = true)
    fun findBySocialAccount(
        socialProvider: SocialProvider,
        socialId: String,
    ): User? {
        return userRepository.findBySocialProviderAndSocialId(socialProvider, socialId)
    }

    @Transactional
    fun updateNickname(
        userId: String,
        nickname: String,
    ): String {
        val normalized = normalizeAndValidateNickname(nickname)
        val key = createNicknameComparisonKey(normalized)

        // 회원 행을 단일 UPDATE로 수정한다. 가입이나 다른 회원의 수정과 경쟁하면 DB 유니크 제약이 한 명만 허용한다.
        val updated = try {
            userRepository.updateNickname(userId, normalized, key)
        } catch (exception: DataIntegrityViolationException) {
            if (exception.findCause<ConstraintViolationException>()?.constraintName == User.NICKNAME_UNIQUE_CONSTRAINT) {
                throw CustomException(
                    ErrorCode.NICKNAME_TAKEN,
                    cause = exception,
                )
            }
            throw exception
        }
        if (updated == 0) {
            throw CustomException(ErrorCode.UNAUTHORIZED)
        }

        return normalized
    }

    @Transactional(readOnly = true)
    fun isNicknameAvailableForEdit(
        userId: String,
        nickname: String,
    ): Boolean {
        val nicknameKey = createNicknameComparisonKey(normalizeAndValidateNickname(nickname))

        return !userRepository.existsByNicknameKeyAndIdNot(nicknameKey, userId)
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
        // HTTP 밖에서 호출해도 과도한 원문을 정규화하거나 DB 조회에 사용하지 않는다.
        if (nickname.length > User.MAX_RAW_NICKNAME_LENGTH) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 앞뒤 공백과 중간 연속 공백을 먼저 정리해야 길이와 중복 검사가 같은 값을 기준으로 한다.
        val normalizedNickname = Normalizer.normalize(
            nickname.trim().replace(WHITESPACE, " "),
            Normalizer.Form.NFC,
        )
        val nicknameLength = normalizedNickname.codePointCount(0, normalizedNickname.length)
        if (nicknameLength !in User.MIN_NICKNAME_LENGTH..User.MAX_NICKNAME_LENGTH) {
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

    private fun createNicknameComparisonKey(
        nickname: String,
    ): String {
        return Normalizer.normalize(nickname, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    }

    companion object {
        private val WHITESPACE = Regex("[\\p{Z}\\s]+")

        // Unicode 15.0 Default_Ignorable 중 C 범주가 아닌 문자와 빈 점자 U+2800도 거절한다.
        // 조용히 제거하면 입력과 표시가 달라지므로, 보이는 이름 뒤에 붙인 경우도 입력 오류로 알린다.
        private val UNSAFE_CHARACTERS = Regex("[\\p{C}\\u034F\\u115F-\\u1160\\u17B4-\\u17B5\\u180B-\\u180F\\u2800\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }
}
