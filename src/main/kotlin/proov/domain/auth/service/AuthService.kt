package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.user.service.UserService
import java.time.ZoneId

// 외부 검증이 끝난 뒤 회원 조회와 생성의 DB 트랜잭션을 담당한다.
@Service
class AuthService(
    private val userService: UserService,
    private val refreshTokenService: RefreshTokenService,
) {
    @Transactional
    fun login(
        identity: VerifiedSocialAccount,
    ): TokenResponse? {
        // 회원이 없으면 앱이 프로필 설정을 진행하도록 null을 반환한다.
        val user = userService.findBySocialAccountForUpdate(identity.provider, identity.socialId) ?: return null

        return refreshTokenService.issueTokens(user.id)
    }

    @Transactional
    fun signUp(
        identity: VerifiedSocialAccount,
        nickname: String,
        timeZone: ZoneId? = null,
    ): TokenResponse {
        // 토큰 발급에 실패하면 회원 생성도 롤백해 반쪽 가입을 막는다.
        val registeredUser = userService.register(identity.provider, identity.socialId, nickname, timeZone)

        return refreshTokenService.issueTokens(registeredUser.id)
    }
}
