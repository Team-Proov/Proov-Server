package proov.domain.auth.service

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import java.nio.ByteBuffer
import java.security.MessageDigest

@Service
class SocialAccountLockService(
    private val jdbcTemplate: JdbcTemplate,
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
        val accounts = jdbcTemplate.query(
            "select social_provider, social_id from ${User.TABLE_NAME} where id = ? and deleted_at is null",
            { result, _ -> ofIgnoreCase<SocialProvider>(result.getString("social_provider")) to result.getString("social_id") },
            userId,
        )
        accounts.singleOrNull()?.let {
            lock(it.first, it.second)
        }
    }
}
