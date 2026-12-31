package proov.domain.user.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import java.time.Instant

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

    @Lock(LockModeType.PESSIMISTIC_READ)
    fun findSharedById(
        userId: String,
    ): User?

    // 첫 인증이 동시에 들어와도 한 요청만 온보딩을 완료한다. 닉네임과 시간대 등 다른 회원 정보는 덮어쓰지 않는다.
    @Modifying
    @Query(
        """
            update User u set u.onboardingCompleted = true, u.updatedAt = :completedAt
            where u.id = :userId and u.onboardingCompleted = false
        """,
    )
    fun completeOnboarding(
        userId: String,
        completedAt: Instant,
    )

    fun existsByNicknameKey(
        nicknameKey: String,
    ): Boolean

    // 닉네임 추천 후보 가운데 이미 쓰이는 이름을 후보마다 조회하지 않고 한 번에 읽는다.
    @Query("select member.nicknameKey from User member where member.nicknameKey in :nicknameKeys")
    fun findUsedNicknameKeys(
        nicknameKeys: Collection<String>,
    ): Set<String>
}
