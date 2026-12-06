package proov.domain.user.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.SQLDelete
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseEntity

@Entity
@Table(
    name = "users",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_users_social_account", columnNames = ["social_provider", "social_id"]),
        UniqueConstraint(name = "uk_users_nickname", columnNames = ["nickname_key"]),
    ],
)
// 탈퇴 이력은 보존하되 식별 정보와 닉네임을 해제해 재가입이 과거 계정을 복구하지 않게 한다.
@SQLDelete(sql = "UPDATE users SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP, social_id = NULL, nickname = '탈퇴한 사용자', nickname_key = NULL WHERE id = ?")
class User protected constructor(
    socialProvider: SocialProvider,
    socialId: String,
    nickname: String,
    nicknameKey: String,
) : BaseEntity() {

    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "회원 IDX")
    lateinit var id: String
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    var socialProvider: SocialProvider = socialProvider
        protected set

    @Column(comment = "소셜 계정 ID")
    var socialId: String? = socialId
        protected set

    @Column(nullable = false, length = MAX_NICKNAME_LENGTH, comment = "닉네임")
    var nickname: String = nickname
        protected set

    @Column(length = 512, comment = "닉네임 비교 키")
    var nicknameKey: String? = nicknameKey
        protected set

    companion object {
        const val MIN_NICKNAME_LENGTH = 1
        const val MAX_NICKNAME_LENGTH = 15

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
