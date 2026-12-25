package proov.domain.user.facade

import org.springframework.stereotype.Component
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.LoginAttemptService
import proov.domain.auth.service.SocialUnlinkService
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.enums.SocialProvider
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Component
class UserFacade(
    private val userService: UserService,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val loginAttemptService: LoginAttemptService,
    private val socialUnlinkService: SocialUnlinkService,
    private val appleOAuthClient: AppleOAuthClient,
) {
    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 로그인에서 남겨 둔 미가입 계정의 로그인 시도가 아직 유효한지 확인한다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 외부 공개키 조회는 DB 트랜잭션 밖에서 끝낸다. 파사드에 트랜잭션을 걸지 않는 이유다.
        // 서명과 nonce를 검증한 소셜 계정만 회원 생성 서비스에 전달한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken, loginAttempt.nonceHash)

        // Apple 인가 코드는 한 번만 교환할 수 있다. 가입이 거절될 것이 분명하면 교환하기 전에 알려 코드를 헛되이 쓰지 않는다.
        // 동시에 들어온 가입과의 닉네임 충돌은 가입 트랜잭션의 DB 제약이 다시 확인한다.
        if (command.provider == SocialProvider.APPLE) {
            socialUnlinkService.validateUnlinkCompleted(verifiedSocialAccount.provider, verifiedSocialAccount.socialId)
            if (!userService.isNicknameAvailable(command.nickname)) {
                throw CustomException(ErrorCode.NICKNAME_TAKEN)
            }
        }
        val appleCredential = appleOAuthClient.exchangeIfApple(
            command.provider,
            command.authorizationCode,
            verifiedSocialAccount,
        )

        return userService.signUp(verifiedSocialAccount, command.nickname, loginAttempt.id, appleCredential)
    }
}
