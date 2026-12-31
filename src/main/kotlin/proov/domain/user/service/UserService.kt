package proov.domain.user.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.service.LoginAttemptService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.auth.service.SocialCredentialService
import proov.domain.auth.service.SocialUnlinkService
import proov.domain.user.component.AnonymousNicknameGenerator
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.entity.User
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.entity.UserWithdrawal
import proov.domain.user.enums.SocialProvider
import proov.domain.user.enums.WithdrawalReason
import proov.domain.user.repository.UserRepository
import proov.domain.user.repository.UserWithdrawalRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant

@Service
class UserService(
    private val userRepository: UserRepository,
    private val userWithdrawalRepository: UserWithdrawalRepository,
    private val loginAttemptService: LoginAttemptService,
    private val refreshTokenService: RefreshTokenService,
    private val socialUnlinkService: SocialUnlinkService,
    private val socialCredentialService: SocialCredentialService,
    private val anonymousNicknameGenerator: AnonymousNicknameGenerator,
) {
    @Transactional
    fun signUp(
        verifiedSocialAccount: VerifiedSocialAccount,
        nickname: String,
        loginAttemptId: String,
        appleCredential: AppleCredential?,
    ): TokenResponse {
        // 로그인 시도 사용, 회원 생성과 첫 토큰 발급을 한 트랜잭션에 묶는다.
        // 닉네임 중복이나 토큰 발급 오류로 실패하면 사용 처리도 되돌아가 같은 로그인 시도로 다시 가입할 수 있다.
        // Apple은 UserFacade가 인가 코드를 이미 교환했으므로 같은 코드로는 다시 가입할 수 없고, Apple 로그인으로 새 코드를 받아야 한다.
        loginAttemptService.consume(loginAttemptId)

        // 탈퇴한 계정의 소셜 연결 해제가 끝나기 전에는 같은 계정으로 다시 가입할 수 없다.
        socialUnlinkService.validateUnlinkCompleted(verifiedSocialAccount.provider, verifiedSocialAccount.socialId)

        // 중복 조회와 같은 보정 및 검증을 거친 값만 회원에 저장한다.
        val user = User.create(verifiedSocialAccount.provider, verifiedSocialAccount.socialId, nickname)

        if (userRepository.findBySocialProviderAndSocialId(verifiedSocialAccount.provider, verifiedSocialAccount.socialId) != null) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }

        userRepository.save(user)
        flushAndTranslateUserConflict()
        if (appleCredential != null) {
            socialCredentialService.saveAppleCredential(user.id, appleCredential)
        }

        return refreshTokenService.issueTokens(user.id)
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
        completedAt: Instant,
    ) {
        // 모임을 잠그기 전에 회원 행의 변경을 즉시 실행한다. 같은 트랜잭션에서 기존 회원 엔티티를 다시 저장하지 않는다.
        userRepository.completeOnboarding(userId, completedAt)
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

        // 동시 저장의 중복은 가입과 같은 DB 제약으로 판정한다. 이전 이름은 커밋 후 다른 회원이 사용할 수 있다.
        flushAndTranslateUserConflict()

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

    // 같은 회원의 모임 생성과 입장은 함께 진행하되, 탈퇴처럼 회원을 변경하는 요청과는 차례를 기다린다.
    @Transactional
    fun getByIdForShare(
        userId: String,
    ): User {
        return userRepository.findSharedById(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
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

    // 가입 화면에 채울 이름 하나만 고른다. 이름을 예약하지 않으므로 최종 중복 판정은 가입할 때 DB 유니크 제약이 맡는다.
    @Transactional(readOnly = true)
    fun suggestNickname(): String {
        // 가입과 같은 보정과 검증을 거친 후보만 남겨, 추천받은 이름이 가입에서 형식 오류로 거절되지 않게 한다.
        val nicknamesByKey = anonymousNicknameGenerator.generateCandidates()
            .map { normalizeAndValidateNickname(it) }
            .associateBy { createNicknameComparisonKey(it) }

        // 후보마다 조회하지 않고 이미 쓰이는 비교 키를 한 번에 읽는다.
        val usedNicknameKeys = userRepository.findUsedNicknameKeys(nicknamesByKey.keys)

        // 숫자 없는 이름이 앞에 오는 후보 순서대로 쓰이지 않은 첫 이름을 고른다.
        // 모두 쓰였으면 다른 회원의 이름을 추천하지 않고, 앱이 다시 요청해 새 후보를 받게 한다.
        return nicknamesByKey.entries.firstOrNull { it.key !in usedNicknameKeys }?.value
            ?: throw CustomException(ErrorCode.SERVICE_UNAVAILABLE)
    }

    // 회원 변경 SQL을 실행하고 닉네임 또는 소셜 계정의 중복 제약 위반을 회원 오류 코드로 바꾼다.
    // 사전 조회 이후의 동시 저장도 판별한다. flush는 커밋이 아니며 실패하면 호출 중인 트랜잭션은 롤백된다.
    private fun flushAndTranslateUserConflict() {
        try {
            userRepository.flush()
        } catch (exception: DataIntegrityViolationException) {
            val constraintName = generateSequence<Throwable>(exception) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .firstOrNull()
                ?.constraintName

            // 회원의 두 유니크 제약만 도메인 오류로 바꾸고, 다른 저장소 오류는 그대로 전달한다.
            val errorCode = when (constraintName) {
                User.NICKNAME_UNIQUE_CONSTRAINT -> ErrorCode.NICKNAME_TAKEN
                User.SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT -> ErrorCode.ALREADY_SIGNED_UP
                else -> throw exception
            }

            throw CustomException(errorCode, cause = exception)
        }
    }
}
