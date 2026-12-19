package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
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
    private val socialUnlinkService: SocialUnlinkService,
    private val socialCredentialService: SocialCredentialService,
) {
    @Transactional
    fun login(
        identity: VerifiedSocialAccount,
        appleCredential: AppleCredential?,
    ): TokenResponse {
        // AuthFacade가 가입 여부를 확인하고 로그인 시도를 사용 처리한 사이에 회원이 사라진 경우다.
        // 시도는 이미 사용했으므로 앱이 로그인 시작부터 다시 진행하도록 안내한다.
        val user = userService.findBySocialAccountForUpdate(identity.provider, identity.socialId)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)

        // Apple은 로그인할 때마다 새로 교환한 재발급 토큰으로 바꿔 둔다. 회원탈퇴 때 가장 최근 토큰의 폐기를 요청한다.
        if (appleCredential != null) {
            socialCredentialService.saveAppleCredential(user.id, appleCredential)
        }

        return refreshTokenService.issueTokens(user.id)
    }

    // 로그인 시도를 사용 처리하기 전에 가입 여부만 확인한다. 미가입 계정의 시도는 회원가입 때까지 남겨 둬야 한다.
    @Transactional(readOnly = true)
    fun isRegistered(
        identity: VerifiedSocialAccount,
    ): Boolean {
        // 탈퇴한 계정의 연결 해제가 남아 있으면 프로필 입력으로 안내하지 않고 여기서 409로 알린다.
        socialUnlinkService.validateUnlinkCompleted(identity.provider, identity.socialId)

        return userService.findBySocialAccount(identity.provider, identity.socialId) != null
    }
}
