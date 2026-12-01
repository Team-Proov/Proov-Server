package proov.domain.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.enums.SocialProvider
import proov.domain.user.entity.User
import proov.domain.user.entity.UserWithdrawal
import proov.domain.user.enums.WithdrawalReason
import proov.domain.user.model.Nickname
import proov.domain.user.repository.UserRepository
import proov.domain.user.repository.UserWithdrawalRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Service
class UserService(
    private val userRepository: UserRepository,
    private val withdrawalRepository: UserWithdrawalRepository,
) {
    @Transactional
    fun register(
        socialProvider: SocialProvider,
        socialId: String,
        nickname: Nickname,
        signupTokenHash: String,
    ): User {
        // 사전 오류는 친절하게 반환하되 동시 중복은 DB 제약으로 최종 차단한다.
        if (userRepository.findBySocialProviderAndSocialId(socialProvider, socialId) != null) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }
        return userRepository.saveAndFlush(User.create(socialProvider, socialId, nickname, signupTokenHash))
    }

    @Transactional(readOnly = true)
    fun getById(
        userId: String,
    ): User {
        return userRepository.findById(userId).orElseThrow { CustomException(ErrorCode.UNAUTHORIZED) }
    }

    @Transactional(readOnly = true)
    fun isNicknameAvailable(
        nickname: Nickname,
    ): Boolean {
        return !userRepository.existsByNicknameKey(nickname.comparisonKey)
    }

    @Transactional
    fun withdraw(
        user: User,
        reason: WithdrawalReason,
        detail: String?,
    ) {
        // 사유와 soft delete가 일부만 반영되지 않도록 같은 트랜잭션에서 처리한다.
        withdrawalRepository.save(UserWithdrawal.create(user.id, reason, detail))
        userRepository.delete(user)
        userRepository.flush()
    }
}
