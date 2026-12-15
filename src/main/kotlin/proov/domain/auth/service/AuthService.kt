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
    private val loginAttemptService: LoginAttemptService,
) {
    @Transactional
    fun login(
        identity: VerifiedSocialAccount,
    ): TokenResponse {
        // AuthFacade가 가입 여부를 확인하고 로그인 시도를 사용 처리한 사이에 회원이 사라진 경우다.
        // 시도는 이미 사용했으므로 앱이 로그인 시작부터 다시 진행하도록 안내한다.
        val user = userService.findBySocialAccountForUpdate(identity.provider, identity.socialId)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)

        return refreshTokenService.issueTokens(user.id)
    }

    @Transactional
    fun signUp(
        identity: VerifiedSocialAccount,
        nickname: String,
        loginAttemptId: String,
    ): TokenResponse {
        // 로그인 시도의 사용 처리를 가입 트랜잭션에 묶는다. 닉네임 오류나 중복으로 가입이 롤백되면 사용 처리도 되돌아가
        // 앱이 같은 소셜 인증 정보로 닉네임만 고쳐 다시 제출할 수 있다.
        loginAttemptService.consume(loginAttemptId)

        // 토큰 발급에 실패하면 회원 생성도 롤백해 반쪽 가입을 막는다.
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname)

        return refreshTokenService.issueTokens(registeredUser.id)
    }

    // 로그인 시도를 사용 처리하기 전에 가입 여부만 확인한다. 미가입 계정의 시도는 회원가입 때까지 남겨 둬야 한다.
    fun isRegistered(
        identity: VerifiedSocialAccount,
    ): Boolean {
        return userService.findBySocialAccount(identity.provider, identity.socialId) != null
    }
}
