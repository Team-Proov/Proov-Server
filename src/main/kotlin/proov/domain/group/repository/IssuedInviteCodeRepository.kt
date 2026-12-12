package proov.domain.group.repository

import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import proov.domain.group.entity.IssuedInviteCode

interface IssuedInviteCodeRepository : Repository<IssuedInviteCode, String> {
    // 발급 이력이 없는 기존 모임의 코드도 제외한다.
    // PostgreSQL의 ON CONFLICT는 동시 발급이 겹쳐도 트랜잭션을 유지해 다른 후보로 재시도할 수 있다.
    // 네이티브 INSERT는 JPA 감사 리스너를 거치지 않으므로 발급 이력의 생성과 수정 시각도 함께 기록한다.
    @Modifying
    @Query(
        value = """
            insert into issued_invite_codes (code, created_at, updated_at)
            select :code, statement_timestamp(), statement_timestamp()
            where not exists (select 1 from groups where invite_code = :code)
            on conflict (code) do nothing
        """,
        nativeQuery = true,
    )
    fun recordIfUnused(
        code: String,
    ): Int
}
