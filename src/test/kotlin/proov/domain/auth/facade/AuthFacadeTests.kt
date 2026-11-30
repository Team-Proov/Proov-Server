package proov.domain.auth.facade

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.verify
import proov.domain.auth.dto.LoginChallenge
import proov.domain.auth.dto.RefreshResult
import proov.domain.auth.dto.SignupIdentity
import proov.domain.auth.dto.VerifiedSocialIdentity
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.store.LoginChallengeStore
import proov.domain.auth.store.SignupTokenStore
import proov.domain.auth.token.OpaqueTokens
import proov.domain.user.enums.SocialProvider
import proov.global.auth.jwt.dto.TokenDto
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant

class AuthFacadeTests : StringSpec({
    val identity = SignupIdentity(SocialProvider.KAKAO, "social-account")
    val verifiedIdentity = VerifiedSocialIdentity(SocialProvider.KAKAO, "social-account", "app")
    val challenge = LoginChallenge(SocialProvider.KAKAO, "nonce")
    val expiresAt = Instant.parse("2026-12-01T00:00:00Z")
    val tokens = TokenResponse.from(TokenDto.of("access", expiresAt), TokenDto.of("refresh", expiresAt))

    "신규 로그인은 검증 후 일회용 시도를 소비하고 가입 대기 토큰만 발급한다" {
        val verifier = mockk<SocialTokenVerifier>()
        val store = mockk<SignupTokenStore>()
        val service = mockk<AuthService>()
        val challenges = mockk<LoginChallengeStore>()
        every { challenges.find("login", SocialProvider.KAKAO) } returns challenge
        every { challenges.consume("login", challenge) } just Runs
        every { verifier.verify(SocialProvider.KAKAO, "id-token", "nonce") } returns verifiedIdentity
        every { service.login(identity) } returns null
        every { store.issue(identity) } returns TokenDto.of("signup", expiresAt)
        val response = AuthFacade(verifier, store, service, challenges, mockk(), mockk())
            .login(LoginCommand(SocialProvider.KAKAO, "id-token", "login"))
        response.status shouldBe "SIGNUP_REQUIRED"
        response.signupToken shouldBe "signup"
        response.tokens shouldBe null
        verify(exactly = 1) { challenges.consume("login", challenge) }
    }
    "등록 회원은 Redis에 가입 대기를 추가하지 않는다" {
        val verifier = mockk<SocialTokenVerifier>()
        val store = mockk<SignupTokenStore>()
        val service = mockk<AuthService>()
        val challenges = mockk<LoginChallengeStore>()
        every { challenges.find("login", SocialProvider.KAKAO) } returns challenge
        every { challenges.consume("login", challenge) } just Runs
        every { verifier.verify(SocialProvider.KAKAO, "id-token", "nonce") } returns verifiedIdentity
        every { service.login(identity) } returns tokens
        AuthFacade(verifier, store, service, challenges, mockk(), mockk())
            .login(LoginCommand(SocialProvider.KAKAO, "id-token", "login")).status shouldBe "SIGNED_IN"
        verify(exactly = 0) { store.issue(any()) }
    }
    "ID 토큰 검증 실패 시 로그인 시도를 소비하지 않는다" {
        val verifier = mockk<SocialTokenVerifier>()
        val challenges = mockk<LoginChallengeStore>()
        every { challenges.find("login", SocialProvider.KAKAO) } returns challenge
        every { verifier.verify(any(), any(), any()) } throws CustomException(ErrorCode.INVALID_ID_TOKEN)
        shouldThrow<CustomException> {
            AuthFacade(verifier, mockk(), mockk(), challenges, mockk(), mockk())
                .login(LoginCommand(SocialProvider.KAKAO, "bad-token", "login"))
        }
        verify(exactly = 0) { challenges.consume(any(), any()) }
    }
    "가입 실패 시 임시 토큰을 삭제하지 않는다" {
        val store = mockk<SignupTokenStore>()
        val service = mockk<AuthService>()
        every { store.find("signup") } returns identity
        every { service.signup(identity, any(), OpaqueTokens.hash("signup")) } throws CustomException(ErrorCode.ALREADY_SIGNED_UP)
        shouldThrow<CustomException> {
            AuthFacade(mockk(), store, service, mockk(), mockk(), mockk()).signup("signup", "수달")
        }.errorCode shouldBe ErrorCode.ALREADY_SIGNED_UP
        verify(exactly = 0) { store.removeAfterSignup(any()) }
    }
    "가입 성공 후에만 가입 토큰을 정리한다" {
        val store = mockk<SignupTokenStore>()
        val service = mockk<AuthService>()
        every { store.find("signup") } returns identity
        every { service.signup(identity, any(), OpaqueTokens.hash("signup")) } returns tokens
        every { store.removeAfterSignup("signup") } just Runs
        AuthFacade(mockk(), store, service, mockk(), mockk(), mockk()).signup("signup", "수달") shouldBe tokens
        verify(exactly = 1) { store.removeAfterSignup("signup") }
    }
    "회전 충돌과 재사용은 서로 다른 오류로 변환한다" {
        val service = mockk<AuthService>()
        val facade = AuthFacade(mockk(), mockk(), service, mockk(), mockk(), mockk())
        every { service.refresh("old") } returns RefreshResult.Race
        shouldThrow<CustomException> { facade.refresh("old") }.errorCode shouldBe ErrorCode.REFRESH_TOKEN_RACE
        every { service.refresh("old") } returns RefreshResult.Reused
        shouldThrow<CustomException> { facade.refresh("old") }.errorCode shouldBe ErrorCode.REFRESH_TOKEN_REUSED
    }
    "토큰 문자열 표현은 자격증명을 노출하지 않는다" {
        TokenDto.of("do-not-log", expiresAt).toString().contains("do-not-log") shouldBe false
        tokens.toString().contains("accessToken=access") shouldBe false
        LoginCommand(SocialProvider.APPLE, "secret-id-token", "secret-login", "secret-code")
            .toString().contains("secret") shouldBe false
    }
})
