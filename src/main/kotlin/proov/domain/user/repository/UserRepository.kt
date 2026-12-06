package proov.domain.user.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import jakarta.persistence.LockModeType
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

    fun existsByNicknameKey(
        nicknameKey: String,
    ): Boolean
}
