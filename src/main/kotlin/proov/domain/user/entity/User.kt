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
import proov.domain.user.model.Nickname
import proov.global.common.entity.BaseEntity

@Entity
@Table(
    name = "users",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_users_social_account", columnNames = ["social_provider", "social_id"]),
        UniqueConstraint(name = "uk_users_nickname", columnNames = ["nickname_key"]),
        UniqueConstraint(name = "uk_users_signup_token", columnNames = ["signup_token_hash"]),
    ],
)
// 탈퇴 이력은 보존하되 식별 정보와 닉네임을 해제해 재가입이 과거 계정을 복구하지 않게 한다.
@SQLDelete(sql = "UPDATE users SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP, social_id = NULL, nickname = '탈퇴한 사용자', nickname_key = NULL WHERE id = ?")
class User protected constructor(
    socialProvider: SocialProvider,
    socialId: String,
    nickname: Nickname,
    signupTokenHash: String,
) : BaseEntity() {

    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "회원 IDX")
    // 저장 시 TSID가 할당되며, 외부의 임의 변경으로 회원 참조가 깨지는 것을 막는다.
    lateinit var id: String
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    var socialProvider: SocialProvider = socialProvider
        protected set

    @Column(comment = "소셜 계정 ID")
    var socialId: String? = socialId
        protected set

    @Column(nullable = false, length = 120, comment = "닉네임")
    var nickname: String = nickname.value
        protected set

    @Column(length = 512, comment = "닉네임 비교 키")
    var nicknameKey: String? = nickname.comparisonKey
        protected set

    // Redis 정리가 실패해도 이미 가입에 사용한 토큰이 탈퇴 후 재사용되지 않게 보존한다.
    @Column(length = 64, updatable = false, comment = "사용한 가입 토큰 해시")
    var signupTokenHash: String? = signupTokenHash
        protected set

    // 온보딩을 마친 뒤 모임을 나가더라도 처음 단계로 돌아가지 않도록 완료 상태를 남긴다.
    @Column(nullable = false, options = "DEFAULT false", comment = "온보딩 완료 여부")
    var onboardingCompleted: Boolean = false
        protected set

    fun completeOnboarding() {
        onboardingCompleted = true
    }

    companion object {
        fun create(
            socialProvider: SocialProvider,
            socialId: String,
            nickname: Nickname,
            signupTokenHash: String,
        ): User {
            return User(socialProvider, socialId, nickname, signupTokenHash)
        }
    }
}
