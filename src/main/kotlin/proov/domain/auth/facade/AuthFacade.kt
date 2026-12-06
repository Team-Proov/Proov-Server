package proov.domain.auth.facade

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.auth.dto.SignupIdentity
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.command.SignupCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 외부 공개키 조회가 DB 커넥션을 점유하지 않도록 소셜 검증을 트랜잭션 밖에서 끝낸다.
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val authService: AuthService,
) {
    fun login(
        command: LoginCommand,
    ): LoginResponse {
        // 서명과 클레임을 검증한 소셜 계정으로만 회원을 조회한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken)
        val identity = SignupIdentity.of(verifiedSocialAccount.provider, verifiedSocialAccount.socialId)

        // 회원이 없으면 앱에 프로필 입력이 필요하다고 알리고, 임시 회원이나 가입 토큰은 만들지 않는다.
        val tokenResponse = authService.login(identity)
        if (tokenResponse != null) {
            return LoginResponse.signedIn(tokenResponse)
        }

        return LoginResponse.signupRequired()
    }

    fun signup(
        command: SignupCommand,
    ): TokenResponse {
        // 앱이 보낸 소셜 ID를 믿지 않고, 회원가입 요청의 ID 토큰을 서버에서 다시 검증한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken)
        val identity = SignupIdentity.of(verifiedSocialAccount.provider, verifiedSocialAccount.socialId)

        val tokenResponse = try {
            authService.signup(identity, command.nickname)
        } catch (exception: DataIntegrityViolationException) {
            throwRegistrationConflict(exception)
        }

        return tokenResponse
    }

    // 동시 가입은 사전 조회를 통과할 수 있어 DB 제약이 최종 거절한다.
    // 서비스 트랜잭션이 롤백된 뒤 충돌 원인을 가입 오류로 바꿔 공통 예외 핸들러에 전달한다.
    private fun throwRegistrationConflict(
        exception: DataIntegrityViolationException,
    ): Nothing {
        val constraintName = generateSequence<Throwable>(exception) { it.cause }
            .filterIsInstance<ConstraintViolationException>()
            .firstOrNull()
            ?.constraintName

        // 알려진 가입 충돌만 구분한다. 그 밖의 DB 오류를 사용자 입력 문제로 숨기지 않는다.
        val errorCode = when (constraintName) {
            "uk_users_nickname" -> ErrorCode.NICKNAME_TAKEN
            "uk_users_social_account" -> ErrorCode.ALREADY_SIGNED_UP
            else -> throw exception
        }

        throw CustomException(errorCode, cause = exception)
    }
}
