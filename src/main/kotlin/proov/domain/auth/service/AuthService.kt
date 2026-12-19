package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 소셜 계정으로 기존 회원을 확인하고 로그인 토큰을 발급한다.
@Service
class AuthService(
    private val userService: UserService,
    private val refreshTokenService: RefreshTokenService,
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

    // 로그인 시도를 사용 처리하기 전에 가입 여부만 확인한다. 미가입 계정의 시도는 회원가입 때까지 남겨 둬야 한다.
    fun isRegistered(
        identity: VerifiedSocialAccount,
    ): Boolean {
        return userService.findBySocialAccount(identity.provider, identity.socialId) != null
    }
}
