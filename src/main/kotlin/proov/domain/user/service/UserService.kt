package proov.domain.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.entity.User
import proov.domain.user.entity.UserWithdrawal
import proov.domain.user.enums.SocialProvider
import proov.domain.user.enums.WithdrawalReason
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.repository.UserRepository
import proov.domain.user.repository.UserWithdrawalRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Service
class UserService(
    private val userRepository: UserRepository,
    private val userWithdrawalRepository: UserWithdrawalRepository,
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

    // 기본 REQUIRED 전파로 인증 등록 트랜잭션에 참여한다. 인증 저장이 롤백되면 온보딩 완료도 함께 되돌아간다.
    @Transactional
    fun completeOnboarding(
        userId: String,
    ) {
        // 같은 트랜잭션에서 이미 읽은 회원을 다시 사용하며, 바뀐 값은 커밋할 때 한 번 저장된다.
        getById(userId).completeOnboarding()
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

    @Transactional(readOnly = true)
    fun isNicknameAvailable(
        nickname: String,
    ): Boolean {
        return !userRepository.existsByNicknameKey(createNicknameComparisonKey(normalizeAndValidateNickname(nickname)))
    }

    // 회원 한 행을 잠근다. 기본 REQUIRED 전파로 호출한 서비스의 트랜잭션에 참여하고 그 트랜잭션이 끝날 때 잠금이 풀린다.
    // 토큰 재발급과 로그아웃도 같은 회원 행을 먼저 잠그므로, 탈퇴가 세션을 폐기하는 동안 새 토큰이 발급되지 않는다.
    @Transactional
    fun getByIdForUpdate(
        userId: String,
    ): User {
        return userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
    }

    // 탈퇴 이유 저장과 회원 삭제를 호출한 서비스의 트랜잭션에서 함께 처리해 한쪽만 반영되지 않게 한다.
    @Transactional
    fun withdraw(
        user: User,
        reason: WithdrawalReason,
        detail: String?,
    ) {
        userWithdrawalRepository.save(
            UserWithdrawal.create(user.id, reason, detail),
        )

        // JPA 삭제를 호출하면 User의 @SQLDelete가 삭제 일시를 남기고 소셜 계정 ID와 닉네임 정보를 지운다.
        // 뒤이은 로직이 삭제된 회원을 다시 조회하지 않도록 UPDATE를 바로 보낸다.
        userRepository.delete(user)
        userRepository.flush()
    }
}
