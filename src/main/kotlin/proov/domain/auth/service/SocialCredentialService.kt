package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.entity.SocialCredential
import proov.domain.auth.repository.SocialCredentialRepository

// 회원탈퇴 때 연결을 해제할 소셜 재발급 토큰을 보관한다. 로그인과 회원가입의 트랜잭션에 참여한다.
@Service
class SocialCredentialService(
    private val socialCredentialRepository: SocialCredentialRepository,
) {
    @Transactional
    fun saveAppleCredential(
        userId: String,
        appleCredential: AppleCredential,
    ) {
        val socialCredential = socialCredentialRepository.findByUserIdAndClientId(userId, appleCredential.clientId)

        // 같은 앱으로 처음 로그인한 회원은 새로 저장하고, 다시 로그인한 회원은 최근 토큰으로 교체한다.
        if (socialCredential == null) {
            socialCredentialRepository.save(SocialCredential.create(userId, appleCredential))
        } else {
            socialCredential.replaceRefreshToken(appleCredential)
        }
    }

    // 탈퇴하는 회원의 재발급 토큰을 해제용 값으로 옮겨 반환하고 저장한 토큰은 지운다. 회원탈퇴의 트랜잭션에 참여한다.
    @Transactional
    fun removeAllByUserId(
        userId: String,
    ): List<AppleCredential> {
        val socialCredentials = socialCredentialRepository.findByUserId(userId)
        socialCredentialRepository.deleteAll(socialCredentials)

        return socialCredentials.map { it.toAppleCredential() }
    }
}
