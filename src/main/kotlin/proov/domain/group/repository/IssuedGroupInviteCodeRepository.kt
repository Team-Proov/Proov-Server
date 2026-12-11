package proov.domain.group.repository

import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import proov.domain.group.entity.IssuedGroupInviteCode

interface IssuedGroupInviteCodeRepository : Repository<IssuedGroupInviteCode, String> {
    // 발급 이력이 없는 기존 모임의 코드도 제외한다.
    // PostgreSQL의 ON CONFLICT는 같은 코드를 먼저 예약한 요청이 있어도 트랜잭션을 유지해 새 코드로 재시도할 수 있다.
    // 네이티브 INSERT는 JPA 감사 리스너를 거치지 않으므로 발급 이력의 생성과 수정 시각도 함께 기록한다.
    @Modifying
    @Query(
        value = """
            insert into issued_group_invite_codes (code, created_at, updated_at)
            select :code, statement_timestamp(), statement_timestamp()
            where not exists (select 1 from groups where invite_code = :code)
            on conflict (code) do nothing
        """,
        nativeQuery = true,
    )
    fun reserveUnusedCode(
        code: String,
    ): Int

    // 발급 이력 도입 전에 만들어진 모임도 현재 코드를 교체할 때 이력을 남긴다.
    @Modifying
    @Query(
        value = """
            insert into issued_group_invite_codes (code, created_at, updated_at)
            values (:code, statement_timestamp(), statement_timestamp())
            on conflict (code) do nothing
        """,
        nativeQuery = true,
    )
    fun retainIssuedCode(
        code: String,
    ): Int
}
