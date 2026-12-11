package proov.domain.user.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider

interface UserRepository : JpaRepository<User, String> {
    // 잠금 순서를 결정하는 두 값만 읽어 회원 엔티티를 잠금 전에 영속성 컨텍스트에 적재하지 않는다.
    @Query("select u.socialProvider as provider, u.socialId as socialId from User u where u.id = :userId and u.socialId is not null")
    fun findSocialAccountId(
        userId: String,
    ): SocialAccountId?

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

interface SocialAccountId {
    val provider: SocialProvider
    val socialId: String
}
