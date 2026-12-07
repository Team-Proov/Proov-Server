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
import proov.global.common.entity.BaseCreatedEntity

@Entity
@Table(
    name = "users",
    uniqueConstraints = [
        UniqueConstraint(name = User.SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT, columnNames = ["social_provider", "social_id"]),
        UniqueConstraint(name = User.NICKNAME_UNIQUE_CONSTRAINT, columnNames = ["nickname_key"]),
    ],
)
class User protected constructor(
    socialProvider: SocialProvider,
    socialId: String,
    nickname: String,
    nicknameKey: String,
) : BaseCreatedEntity() {

    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "회원 IDX")
    lateinit var id: String
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    var socialProvider: SocialProvider = socialProvider
        protected set

    @Column(nullable = false, comment = "소셜 계정 ID")
    var socialId: String = socialId
        protected set

    @Column(nullable = false, length = MAX_NICKNAME_LENGTH, comment = "닉네임")
    var nickname: String = nickname
        protected set

    @Column(nullable = false, length = 512, comment = "닉네임 비교 키")
    var nicknameKey: String = nicknameKey
        protected set

    companion object {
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
            return User(socialProvider, socialId, nickname, nicknameKey)
        }
    }
}
