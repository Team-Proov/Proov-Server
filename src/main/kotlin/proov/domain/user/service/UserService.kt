package proov.domain.user.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.service.LoginAttemptService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.user.component.AnonymousNicknameGenerator
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.dto.response.TimeZoneChangeRejectedResponse
import proov.domain.user.entity.User
import proov.domain.user.entity.User.Companion.createNicknameComparisonKey
import proov.domain.user.entity.User.Companion.normalizeAndValidateNickname
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.global.config.UserProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Service
class UserService(
    private val userRepository: UserRepository,
    private val loginAttemptService: LoginAttemptService,
    private val refreshTokenService: RefreshTokenService,
    private val anonymousNicknameGenerator: AnonymousNicknameGenerator,
    private val userProperties: UserProperties,
    private val clock: Clock,
) {
    @Transactional
    fun signUp(
        verifiedSocialAccount: VerifiedSocialAccount,
        nickname: String,
        timeZone: ZoneId?,
        loginAttemptId: String,
    ): TokenResponse {
        // 로그인 시도 사용, 회원 생성과 첫 토큰 발급을 한 트랜잭션에 묶는다.
        // 닉네임 중복이나 토큰 발급 오류로 실패하면 사용 처리도 되돌아가 같은 가입 요청을 재시도할 수 있다.
        loginAttemptService.consume(loginAttemptId)

        // 중복 조회와 같은 보정 및 검증을 거친 값만 회원에 저장한다.
        val user = User.create(verifiedSocialAccount.provider, verifiedSocialAccount.socialId, nickname)

        if (userRepository.findBySocialProviderAndSocialId(verifiedSocialAccount.provider, verifiedSocialAccount.socialId) != null) {
            throw CustomException(ErrorCode.ALREADY_SIGNED_UP)
        }

        // 앱이 보낸 기기 시간대를 첫 값으로 저장한다. 보내지 않은 회원은 기본 시간대로 날짜를 계산한다.
        if (timeZone != null) {
            user.updateTimeZone(timeZone)
        }

        userRepository.save(user)
        flushAndTranslateUserConflict()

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

        // 앱이 같은 시간대를 다시 보내면 변경 간격을 검사하거나 변경 시각을 갱신하지 않는다.
        val newTimeZone = command.timeZone?.takeUnless { it == user.timeZone }
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        if (newTimeZone != null) {
            validateTimeZoneChangeInterval(user, requestedAt)
        }

        // 시간대를 먼저 바꾸면 닉네임 중복 조회 직전에 Hibernate가 회원 변경을 저장한다.
        // 중복 조회를 마친 뒤 두 값을 함께 저장해 회원 UPDATE를 한 번만 실행한다.
        if (command.nickname != null) {
            changeNickname(user, command.nickname)
        }
        if (newTimeZone != null) {
            user.changeTimeZone(newTimeZone, requestedAt)
        }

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

    // 다른 회원이 쓰는 이름을 먼저 거절해 두 회원이 서로의 닉네임으로 바꾸다가 DB에서 교착되는 것을 막는다.
    private fun changeNickname(
        user: User,
        nickname: String,
    ) {
        val normalizedNickname = normalizeAndValidateNickname(nickname)
        val nicknameKey = createNicknameComparisonKey(normalizedNickname)
        if (nicknameKey != user.nicknameKey && userRepository.existsByNicknameKey(nicknameKey)) {
            throw CustomException(ErrorCode.NICKNAME_TAKEN)
        }

        user.updateNickname(normalizedNickname)
    }

    // 지난 날짜의 인증을 채우려고 시간대를 오가는 것을 제한한다.
    // 동시에 들어온 요청도 앞선 변경 시각을 보도록 회원 행을 잠근 뒤에 검사한다.
    private fun validateTimeZoneChangeInterval(
        user: User,
        requestedAt: Instant,
    ) {
        val nextChangeableAt = user.getNextTimeZoneChangeableAt(userProperties.timeZoneChangeInterval)
        if (nextChangeableAt != null && requestedAt.isBefore(nextChangeableAt)) {
            throw CustomException(
                ErrorCode.TIME_ZONE_CHANGE_TOO_SOON,
                data = TimeZoneChangeRejectedResponse.of(nextChangeableAt),
            )
        }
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
