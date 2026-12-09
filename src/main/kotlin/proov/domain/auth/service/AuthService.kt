package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.SignUpIdentity
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.entity.SocialCredential
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 검증된 소셜 신원으로 회원과 세션을 처리한다. 외부 호출은 Facade에서 끝내고 여기서 DB 트랜잭션을 연다.
@Service
class AuthService(
    private val refreshTokenService: RefreshTokenService,
    private val userService: UserService,
    private val socialCredentialRepository: SocialCredentialRepository,
    private val unlinkTaskRepository: SocialUnlinkTaskRepository,
    private val accountLockService: SocialAccountLockService,
    private val loginChallengeService: LoginChallengeService,
) {
    @Transactional
    fun login(
        identity: SignUpIdentity,
    ): TokenResponse {
        accountLockService.lock(identity.provider, identity.socialId)
        assertNoPendingWithdrawal(identity)

        // 소셜 계정 잠금 다음에 회원 행을 잠가 탈퇴와 발급 순서를 일치시킨다.
        val user = userService.findBySocialAccountForUpdate(identity.provider, identity.socialId)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        saveCredential(user.id, identity)

        return refreshTokenService.issueTokens(user.id)
    }

    @Transactional
    fun signUp(
        identity: SignUpIdentity,
        nickname: String,
        loginChallengeId: String,
    ): TokenResponse {
        // 가입 실패 시 시도 소비도 함께 롤백해 닉네임을 수정하고 다시 제출할 수 있게 한다.
        loginChallengeService.consume(loginChallengeId)

        accountLockService.lock(identity.provider, identity.socialId)
        assertNoPendingWithdrawal(identity)
        // 회원 생성과 첫 세션을 함께 커밋해 반쪽 가입을 막는다.
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname)
        saveCredential(registeredUser.id, identity)

        return refreshTokenService.issueTokens(registeredUser.id)
    }

    // 미가입 계정의 일회용 Apple 코드를 프로필 제출 전에 소비하지 않도록 가입 여부만 먼저 확인한다.
    @Transactional(readOnly = true)
    fun isRegistered(
        identity: SignUpIdentity,
    ): Boolean {
        assertNoPendingWithdrawal(identity)

        return userService.findBySocialAccount(identity.provider, identity.socialId) != null
    }

    // 소모되는 Apple 코드를 교환하기 전에 확인하고, 저장 트랜잭션에서 동시 탈퇴와 닉네임 충돌을 다시 검사한다.
    @Transactional(readOnly = true)
    fun validateAppleSignUp(
        identity: SignUpIdentity,
        nickname: String,
    ) {
        assertNoPendingWithdrawal(identity)
        if (!userService.isNicknameAvailable(nickname)) {
            throw CustomException(ErrorCode.NICKNAME_TAKEN)
        }
    }

    private fun assertNoPendingWithdrawal(
        identity: SignUpIdentity,
    ) {
        if (unlinkTaskRepository.existsByProviderAndSocialIdAndStatus(
            identity.provider,
            identity.socialId,
            UnlinkTaskStatus.MANUAL_REQUIRED,
        )
        ) {
            throw CustomException(ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
        }
        // 외부 해제가 새로 가입한 계정의 연결까지 끊지 않도록 완료 전 재가입을 막는다.
        if (unlinkTaskRepository.existsByProviderAndSocialId(identity.provider, identity.socialId)
        ) {
            throw CustomException(ErrorCode.WITHDRAWAL_PENDING)
        }
    }

    private fun saveCredential(
        userId: String,
        identity: SignUpIdentity,
    ) {
        identity.appleCredential?.let { credential ->
            val existing = socialCredentialRepository.findByUserIdAndClientId(userId, credential.clientId)
            if (existing == null) {
                socialCredentialRepository.save(
                    SocialCredential.create(userId, credential),
                )
            } else {
                existing.replaceToken(credential)
            }
        }
    }
}
