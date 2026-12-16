package proov.domain.user.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.ZoneId

@Service
class UserService(
    private val userRepository: UserRepository,
) {
    @Transactional
    fun register(
        socialProvider: SocialProvider,
        socialId: String,
        nickname: String,
        timeZone: ZoneId? = null,
    ): User {
        // 중복 조회와 같은 보정 및 검증을 거친 값만 회원에 저장한다.
        val user = User(socialProvider, socialId, nickname)
        if (userRepository.findBySocialProviderAndSocialId(socialProvider, socialId) != null
        ) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }

        // 앱이 가입할 때 기기 시간대를 보냈으면 함께 저장한다. 보내지 않은 회원은 기본 시간대로 날짜를 계산한다.
        if (timeZone != null) {
            user.updateTimeZone(timeZone)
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

    // 회원 행 잠금부터 저장까지 한 트랜잭션에서 처리하고, 보낸 항목만 바꾼다. 닉네임 중복은 DB 유니크 제약으로 판정한다.
    @Transactional
    fun updateProfile(
        userId: String,
        command: UpdateProfileCommand,
    ): User {
        // 회원 한 행에만 쓰기 잠금을 잡아 같은 회원의 동시 수정을 차례로 처리한다. 잠금은 이 트랜잭션이 커밋되거나 롤백될 때 풀린다.
        val user = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)

        // 앱이 기기 시간대를 보낸 경우다. 저장한 뒤의 요청부터 이 회원의 오늘을 새 시간대로 계산하고, 이미 저장된 날짜는 바꾸지 않는다.
        if (command.timeZone != null) {
            user.updateTimeZone(command.timeZone)
        }

        // 가입과 같은 보정과 검증을 거쳐 표시 이름과 비교 키를 함께 바꾼다. 현재 이름을 다시 보내면 바뀌는 값이 없어 그대로 성공한다.
        if (command.nickname != null) {
            user.updateNickname(command.nickname)
        }

        // UPDATE를 먼저 보내 다른 회원이 쓰는 이름이면 커밋 전에 거절한다. 사전 조회만으로는 동시에 들어온 가입과 수정을 막을 수 없다.
        // 닉네임이 거절되면 함께 보낸 시간대도 롤백된다.
        try {
            userRepository.flush()
        } catch (exception: DataIntegrityViolationException) {
            throwNicknameConflict(exception)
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

    // 프로필 수정 화면의 중복 확인이다. 가입 전 조회와 달리 요청한 회원이 현재 쓰는 이름은 사용 가능으로 본다.
    @Transactional(readOnly = true)
    fun isNicknameAvailableForUser(
        userId: String,
        nickname: String,
    ): Boolean {
        val user = getById(userId)
        val nicknameKey = createNicknameComparisonKey(normalizeAndValidateNickname(nickname))

        // 대소문자나 전각처럼 표기만 다른 본인 이름도 비교 키가 같아 그대로 저장할 수 있다.
        if (nicknameKey == user.nicknameKey) {
            return true
        }

        return !userRepository.existsByNicknameKey(nicknameKey)
    }

    // 닉네임 유니크 제약 충돌만 닉네임 중복으로 바꾼다. 그 밖의 DB 오류를 사용자 입력 문제로 숨기지 않는다.
    private fun throwNicknameConflict(
        exception: DataIntegrityViolationException,
    ): Nothing {
        val constraintName = generateSequence<Throwable>(exception) { it.cause }
            .filterIsInstance<ConstraintViolationException>()
            .firstOrNull()
            ?.constraintName
        if (constraintName != User.NICKNAME_UNIQUE_CONSTRAINT) {
            throw exception
        }

        throw CustomException(
            ErrorCode.NICKNAME_TAKEN,
            cause = exception,
        )
    }
}
