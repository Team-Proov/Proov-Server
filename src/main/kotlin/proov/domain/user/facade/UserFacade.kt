package proov.domain.user.facade

import org.springframework.stereotype.Component
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.LoginAttemptService
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.service.UserService

@Component
class UserFacade(
    private val userService: UserService,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val loginAttemptService: LoginAttemptService,
) {
    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 로그인에서 남겨 둔 미가입 계정의 로그인 시도가 아직 유효한지 확인한다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 외부 공개키 조회는 DB 트랜잭션 밖에서 끝낸다. 파사드에 트랜잭션을 걸지 않는 이유다.
        // 서명과 nonce를 검증한 소셜 계정만 회원 생성 서비스에 전달한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(
            command.provider,
            command.idToken,
            loginAttempt.nonceHash,
        )

        return userService.signUp(verifiedSocialAccount, command.nickname, loginAttempt.id)
    }
}
