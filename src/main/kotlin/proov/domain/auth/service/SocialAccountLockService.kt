package proov.domain.auth.service

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import java.nio.ByteBuffer
import java.security.MessageDigest

@Service
class SocialAccountLockService(
    private val jdbcTemplate: JdbcTemplate,
    private val userRepository: UserRepository,
) {
    @Transactional(propagation = Propagation.MANDATORY)
    fun lock(
        provider: SocialProvider,
        socialId: String,
    ) {
        // 아직 회원 행이 없는 가입도 탈퇴 작업과 직렬화한다. PostgreSQL이 트랜잭션 종료 시 잠금을 해제한다.
        val accountBytes = (provider.name + ":" + socialId).toByteArray(Charsets.UTF_8)
        val lockKey = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(accountBytes)).long
        jdbcTemplate.query(
            "select pg_advisory_xact_lock(?)",
            { _, _ -> Unit },
            lockKey,
        )
    }

    @Transactional(propagation = Propagation.MANDATORY)
    fun lockByUserId(
        userId: String,
    ) {
        // 회원 행 잠금보다 먼저 같은 소셜 계정 잠금을 잡아 로그인과 잠금 순서를 일치시킨다.
        val account = userRepository.findSocialAccountId(userId) ?: return
        lock(account.provider, account.socialId)
    }
}
