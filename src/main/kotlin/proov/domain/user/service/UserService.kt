package proov.domain.user.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.entity.User
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.enums.SocialProvider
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
        val user = User.create(socialProvider, socialId, nickname)
        if (userRepository.findBySocialProviderAndSocialId(socialProvider, socialId) != null) {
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

    @Transactional
    fun updateProfile(
        userId: String,
        command: UpdateProfileCommand,
    ): User {
        // 같은 회원의 수정은 회원 한 행의 잠금으로 차례대로 처리한다. 이 트랜잭션이 끝나면 잠금이 풀린다.
        val user = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
        val normalizedNickname = normalizeAndValidateNickname(command.nickname)
        val nicknameKey = createNicknameComparisonKey(normalizedNickname)

        // 이미 다른 회원이 쓰는 이름은 변경 전에 거절한다. 서로의 현재 이름을 동시에 교환하다 DB에서 교착되는 것도 막는다.
        if (nicknameKey != user.nicknameKey && userRepository.existsByNicknameKey(nicknameKey)) {
            throw CustomException(ErrorCode.NICKNAME_TAKEN)
        }

        user.updateNickname(normalizedNickname)

        // 사전 조회 뒤 들어온 가입이나 수정과의 경쟁은 DB 유니크 제약으로 최종 판정한다.
        // 이전 비교 키는 이 UPDATE가 커밋될 때 해제되어, 다른 회원이 바로 사용할 수 있다.
        try {
            userRepository.flush()
        } catch (exception: DataIntegrityViolationException) {
            val isNicknameConflict = generateSequence<Throwable>(exception) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .any { it.constraintName == User.NICKNAME_UNIQUE_CONSTRAINT }

            // 닉네임 제약 위반만 409로 바꾼다. 다른 무결성 오류나 저장소 장애는 원래 예외로 전달한다.
            if (!isNicknameConflict) {
                throw exception
            }

            throw CustomException(ErrorCode.NICKNAME_TAKEN, cause = exception)
        }

        return user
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
}
