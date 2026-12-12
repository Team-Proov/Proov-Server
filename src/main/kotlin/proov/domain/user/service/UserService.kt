package proov.domain.user.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.findCause
import proov.global.exception.ErrorCode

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
        val user = User(socialProvider, socialId, nickname)
        if (userRepository.findBySocialProviderAndSocialId(socialProvider, socialId) != null
        ) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }

        // INSERT를 먼저 보내 같은 소셜 계정이나 닉네임의 동시 가입을 DB 유니크 제약으로 거절한다.
        // flush는 커밋이 아니므로, 이후 토큰 발급이 실패하면 회원 생성도 함께 롤백된다.
        return userRepository.saveAndFlush(user)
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
}
