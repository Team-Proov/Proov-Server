package proov.domain.auth.service

import org.springframework.stereotype.Service
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.user.repository.UserRepository
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 소셜 신원 검증, 기존 회원 조회, 우리 토큰 발급을 순서대로 조합한다. 외부 공개키 조회 때문에 트랜잭션을 열지 않는다.
@Service
class AuthService(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val userRepository: UserRepository,
    private val accessTokenGenerator: AccessTokenGenerator,
) {
    fun login(
        command: LoginCommand,
    ): TokenResponse {
        // 외부 검증 중 DB 커넥션을 점유하지 않도록 트랜잭션 없이 먼저 검증한다.
        val socialId = socialTokenVerifier.verify(command.provider, command.idToken)

        // 프로필을 받지 않은 사용자를 미리 생성하지 않도록 가입 여부를 확인한다.
        val user = userRepository.findBySocialProviderAndSocialId(command.provider, socialId)
            ?: throw CustomException(ErrorCode.SIGNUP_REQUIRED)

        // 외부 서비스 토큰을 노출하지 않고 우리 서버 전용 토큰을 발급한다.
        val accessToken = accessTokenGenerator.generate(user.id)

        return TokenResponse.from(accessToken)
    }
}
