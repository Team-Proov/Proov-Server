package proov.domain.promise.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import java.time.ZoneId

interface PromiseRepository : JpaRepository<Promise, String>, PromiseRepositoryCustom {
    // 동시에 탈퇴하거나 종료해도 저장 전까지 참여와 모임 상태를 유지한다.
    @Query(
        value = """
        select m.id from ${GroupMember.TABLE_NAME} m join ${Group.TABLE_NAME} r on r.id = m.room_id
        where m.user_id = :userId and m.room_id = :groupId and m.deleted_at is null
          and r.ended_at is null and r.deleted_at is null
        for share of m, r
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
        select m.id from ${GroupMember.TABLE_NAME} m join ${Group.TABLE_NAME} r on r.id = m.room_id
        where m.id = :membershipId and m.user_id = :userId and m.deleted_at is null
          and r.ended_at is null and r.deleted_at is null
        for share of m, r
    """,
        nativeQuery = true,
    )
    fun lockOwnerMembership(
        membershipId: String,
        userId: String,
    ): String?

    @Query(
        """
        select p as promise, r.id as groupId, r.name as groupName, u.id as ownerId,
               u.nickname as ownerNickname, u.timeZone as ownerTimeZone
        from Promise p join GroupMember ownerMember on ownerMember.id = p.groupMemberId
        join User u on u.id = ownerMember.userId join ProovGroup r on r.id = ownerMember.groupId
        join GroupMember viewer on viewer.groupId = r.id and viewer.userId = :viewerId
        where p.id = :promiseId
    """,
    )
    fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromise?
}

interface VisiblePromise {
    val promise: Promise
    val groupId: String
    val groupName: String
    val ownerId: String
    val ownerNickname: String
    val ownerTimeZone: ZoneId?
}
