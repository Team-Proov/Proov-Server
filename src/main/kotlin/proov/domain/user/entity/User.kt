package proov.domain.user.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseEntity
import java.time.ZoneId

@Entity
@Table(
    name = "users",
    uniqueConstraints = [
        UniqueConstraint(
            name = User.SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT,
            columnNames = ["social_provider", "social_id"],
        ),
        UniqueConstraint(
            name = User.NICKNAME_UNIQUE_CONSTRAINT,
            columnNames = ["nickname_key"],
        ),
    ],
)
class User(
    socialProvider: SocialProvider,
    socialId: String,
    nickname: String,
    nicknameKey: String,
) : BaseEntity() {

    @Id
    @Tsid
    @Column(
        length = 13,
        comment = "회원 IDX",
    )
    lateinit var id: String
        protected set

    @Enumerated(EnumType.STRING)
    @Column(
        nullable = false,
        length = 10,
        comment = "소셜 로그인 제공자",
    )
    var socialProvider: SocialProvider = socialProvider
        protected set

    @Column(
        nullable = false,
        comment = "소셜 계정 ID",
    )
    var socialId: String = socialId
        protected set

    @Column(
        nullable = false,
        length = MAX_NICKNAME_LENGTH,
        comment = "닉네임",
    )
    var nickname: String = nickname
        protected set

    @Column(
        nullable = false,
        length = 512,
        comment = "닉네임 비교 키",
    )
    var nicknameKey: String = nicknameKey
        protected set

    // 첫 인증까지 끝낸 사실을 남겨 모임을 나간 뒤에도 온보딩을 다시 표시하지 않게 한다.
    @Column(
        nullable = false,
        comment = "온보딩 완료 여부",
    )
    var onboardingCompleted: Boolean = false
        protected set

    // 로그인 제공자의 값이 아닌 회원별 날짜 계산 기준이다. 미설정 회원의 기본 시간대는 서비스에서 정한다.
    @Column(comment = "회원의 현지 시간대")
    var timeZone: ZoneId? = null
        protected set

    companion object {
        val DEFAULT_TIME_ZONE: ZoneId = ZoneId.of("Asia/Seoul")

        const val MIN_NICKNAME_LENGTH = 1
        const val MAX_NICKNAME_LENGTH = 15
        const val MAX_RAW_NICKNAME_LENGTH = 100
        const val SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT = "uk_users_social_account"
        const val NICKNAME_UNIQUE_CONSTRAINT = "uk_users_nickname"

        fun create(
            socialProvider: SocialProvider,
            socialId: String,
            nickname: String,
            nicknameKey: String,
        ): User {
            return User(
                socialProvider,
                socialId,
                nickname,
                nicknameKey,
            )
        }
    }

    fun updateTimeZone(timeZone: ZoneId) {
        this.timeZone = timeZone
    }

    fun completeOnboarding() {
        onboardingCompleted = true
    }
}
