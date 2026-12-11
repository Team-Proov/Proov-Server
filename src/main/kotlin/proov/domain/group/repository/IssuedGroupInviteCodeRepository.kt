package proov.domain.group.repository

import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import proov.domain.group.entity.IssuedGroupInviteCode

interface IssuedGroupInviteCodeRepository : Repository<IssuedGroupInviteCode, String> {
    // 기존 모임의 코드와 발급 이력을 모두 확인한다. 동시에 같은 코드를 뽑아도 한 요청만 예약한다.
    // 네이티브 INSERT는 JPA 감사 리스너를 거치지 않으므로 발급 이력의 생성·수정 시각도 함께 기록한다.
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
