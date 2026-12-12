package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 외부 검증이 끝난 뒤 회원 조회와 생성의 DB 트랜잭션을 담당한다.
@Service
class AuthService(
    private val userService: UserService,
    private val refreshTokenService: RefreshTokenService,
    private val loginChallengeService: LoginChallengeService,
) {
    fun isRegistered(
        identity: VerifiedSocialAccount,
    ): Boolean {
        return userService.findBySocialAccount(identity.provider, identity.socialId) != null
    }

    @Transactional
    fun login(
        identity: VerifiedSocialAccount,
    ): TokenResponse {
        // 시도를 소비한 사이 회원이 탈퇴했다면 새 로그인 시도로 다시 시작해야 한다.
        val user = userService.findBySocialAccountForUpdate(identity.provider, identity.socialId)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)

        return refreshTokenService.issueTokens(user.id)
    }

    @Transactional
    fun signUp(
        identity: VerifiedSocialAccount,
        nickname: String,
        loginChallengeId: String,
    ): TokenResponse {
        // 토큰 발급에 실패하면 회원 생성도 롤백해 반쪽 가입을 막는다.
        loginChallengeService.consume(loginChallengeId)
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname)

        return refreshTokenService.issueTokens(registeredUser.id)
    }
}
