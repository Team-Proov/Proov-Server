package proov.domain.promise.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import java.time.LocalDate
import java.time.ZoneId

interface PromiseRepository :
    JpaRepository<Promise, String>,
    PromiseRepositoryCustom {
    // 탈퇴와 같은 순서로 모임 행을 먼저 잠근다. 참여와 모임 상태는 현재 트랜잭션이 끝날 때까지 유지된다.
    @Query(
        value = """
        with locked_group as materialized (
            select r.id from groups r
            where r.id = :groupId and r.ended_at is null and r.deleted_at is null
            for share of r
        )
        select m.id from locked_group r join group_members m on m.group_id = r.id
        where m.user_id = :userId and m.deleted_at is null
        for share of m
    """,
        nativeQuery = true,
    )
    fun lockOpenMembership(
        userId: String,
        groupId: String,
    ): String?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Promise p where p.id = :promiseId")
    fun findForUpdate(
        promiseId: String,
    ): Promise?

    @Query(
        value = """
        with locked_group as materialized (
            select r.id from groups r join group_members owner on owner.group_id = r.id
            where owner.id = :membershipId and owner.user_id = :userId and owner.deleted_at is null
              and r.ended_at is null and r.deleted_at is null
            for share of r
        )
        select m.id from locked_group r join group_members m on m.group_id = r.id
        where m.id = :membershipId and m.user_id = :userId and m.deleted_at is null
        for share of m
    """,
        nativeQuery = true,
    )
    fun lockOwnerMembership(
        membershipId: String,
        userId: String,
    ): String?

    @Query("""
        select exists (select 1 from GroupMember m join Group g on g.id = m.groupId
                       where m.userId = :userId and g.endedAt is null)
    """)
    fun hasOpenGroup(
        userId: String,
    ): Boolean

    @Query("""
        select exists (select 1 from Promise p join GroupMember m on m.id = p.groupMemberId
                       join Group g on g.id = m.groupId where m.userId = :userId and g.endedAt is null)
    """)
    fun hasPromiseInOpenGroup(
        userId: String,
    ): Boolean

    // 주간 캘린더에 걸치는 공약만 읽는다. 모임 참여와 공약 생성의 최신 순서는 유지한다.
    @Query(
        """
        select p as promise, g.id as groupId, g.name as groupName
        from Promise p join GroupMember m on m.id = p.groupMemberId
        join Group g on g.id = m.groupId
        where m.userId = :userId and g.endedAt is null
          and p.startsOn <= :sunday and p.endsOn >= :monday
        order by m.createdAt desc, m.id desc, p.createdAt desc, p.id desc
    """,
    )
    fun findHomePromisesForWeek(
        userId: String,
        monday: LocalDate,
        sunday: LocalDate,
    ): List<GroupPromise>

    @Query(
        """
        select p as promise, r.id as groupId, r.name as groupName, u.id as ownerId,
               u.nickname as ownerNickname, u.timeZone as ownerTimeZone
        from Promise p join GroupMember ownerMember on ownerMember.id = p.groupMemberId
        join User u on u.id = ownerMember.userId join Group r on r.id = ownerMember.groupId
        join GroupMember viewer on viewer.groupId = r.id and viewer.userId = :viewerId
        where p.id = :promiseId
    """,
    )
    fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromise?
}

interface GroupPromise {
    val promise: Promise
    val groupId: String
    val groupName: String
}

interface VisiblePromise : GroupPromise {
    val ownerId: String
    val ownerNickname: String
    val ownerTimeZone: ZoneId?
}
