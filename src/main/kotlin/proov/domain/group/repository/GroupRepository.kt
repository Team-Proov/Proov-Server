package proov.domain.group.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.Group

interface GroupRepository : JpaRepository<Group, String> {
    fun findByInviteCode(
        inviteCode: String,
    ): Group?

    fun existsByInviteCode(
        inviteCode: String,
    ): Boolean

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select groupEntity from ProovGroup groupEntity where groupEntity.inviteCode = :inviteCode")
    fun findByInviteCodeForUpdate(
        inviteCode: String,
    ): Group?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select groupEntity from ProovGroup groupEntity where groupEntity.id = :groupId")
    fun findByIdForUpdate(
        groupId: String,
    ): Group?
}
