package proov.domain.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.component.AnonymousNicknameGenerator
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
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

    @Transactional(readOnly = true)
    fun getById(
        userId: String,
    ): User {
        return userRepository.findById(userId).orElseThrow { CustomException(ErrorCode.UNAUTHORIZED) }
    }

    // 화면에 보일 후보만 추천한다. 회원 생성과 최종 중복 판정은 기존 가입 트랜잭션에서 수행한다.
    @Transactional(readOnly = true)
    fun suggestNickname(): String {
        val candidates = AnonymousNicknameGenerator.generateCandidates()
            .map(::normalizeAndValidateNickname)
            .associateBy(::createNicknameComparisonKey)
        val takenKeys = userRepository.findTakenNicknameKeys(candidates.keys)

        // 후보를 모두 사용 중이면 다른 회원의 닉네임을 추천하지 않고 앱이 다시 요청할 수 있게 한다.
        return candidates.entries.firstOrNull { it.key !in takenKeys }?.value
            ?: throw CustomException(ErrorCode.SERVICE_UNAVAILABLE)
    }

    @Transactional(readOnly = true)
    fun isNicknameAvailable(
        nickname: String,
    ): Boolean {
        return !userRepository.existsByNicknameKey(createNicknameComparisonKey(normalizeAndValidateNickname(nickname)))
    }
}
