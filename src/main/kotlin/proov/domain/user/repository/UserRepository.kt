package proov.domain.user.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider

interface UserRepository : JpaRepository<User, String> {
    fun findBySocialProviderAndSocialId(
        socialProvider: SocialProvider,
        socialId: String,
    ): User?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select member from User member where member.socialProvider = :socialProvider and member.socialId = :socialId")
    fun findBySocialAccountForUpdate(
        socialProvider: SocialProvider,
        socialId: String,
    ): User?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select member from User member where member.id = :userId")
    fun findByIdForUpdate(
        userId: String,
    ): User?

    @Modifying
    @Query("update User m set m.nickname = :nickname, m.nicknameKey = :nicknameKey, m.updatedAt = instant where m.id = :userId")
    fun updateNickname(
        userId: String,
        nickname: String,
        nicknameKey: String,
    ): Int

    fun existsByNicknameKeyAndIdNot(
        nicknameKey: String,
        userId: String,
    ): Boolean

    fun existsByNicknameKey(
        nicknameKey: String,
    ): Boolean
}
