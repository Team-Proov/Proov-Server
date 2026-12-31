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
import proov.global.common.time.TimeZones
import proov.global.common.validation.DisplayNamePolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Entity
@Table(
    name = "users",
    uniqueConstraints = [
        UniqueConstraint(name = User.SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT, columnNames = ["social_provider", "social_id"]),
        UniqueConstraint(name = User.NICKNAME_UNIQUE_CONSTRAINT, columnNames = ["nickname_key"]),
    ],
)
// 탈퇴한 회원의 행과 ID는 남기고 소셜 계정 ID, 닉네임과 비교 키, 시간대를 지운다.
// 두 유니크 제약의 값이 비므로 같은 소셜 계정과 닉네임으로 새 회원이 가입할 수 있고, 이전 기록은 새 회원에 이어지지 않는다.
@SQLDelete(
    sql = "UPDATE users SET deleted_at = statement_timestamp(), updated_at = statement_timestamp(), " +
        "social_id = NULL, nickname = '탈퇴한 사용자', nickname_key = NULL, time_zone = NULL WHERE id = ?",
)
class User(
    socialProvider: SocialProvider,
    socialId: String,
    nickname: String,
) : BaseEntity() {
    // 저장할 때 Hibernate가 ID를 채운다. 외부에서는 읽기만 허용하고 임의 변경은 막는다.
    @Id
    @Tsid
    @Column(length = 13, comment = "회원 IDX")
    lateinit var id: String
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    var socialProvider: SocialProvider = socialProvider
        protected set

    // 탈퇴하면 비운다. 가입한 회원에게는 항상 값이 있다.
    @Column(comment = "소셜 계정 ID")
    var socialId: String? = socialId
        protected set

    @Column(nullable = false, length = DisplayNamePolicy.MAX_STORAGE_LENGTH, comment = "닉네임")
    var nickname: String = normalizeAndValidateNickname(nickname)
        protected set

    // 탈퇴하면 비워 다른 회원이 같은 닉네임을 쓸 수 있게 한다.
    @Column(length = 512, comment = "닉네임 비교 키")
    var nicknameKey: String? = createNicknameComparisonKey(this.nickname)
        protected set

    // 첫 인증까지 끝낸 사실을 남겨 모임을 나간 뒤에도 온보딩을 다시 표시하지 않게 한다.
    @Column(nullable = false, comment = "온보딩 완료 여부")
    var onboardingCompleted: Boolean = false
        protected set

    // 로그인 제공자의 값이 아닌 회원별 날짜 계산 기준이다. 미설정 회원의 기본 시간대는 서비스에서 정한다.
    @Column(comment = "회원의 현지 시간대")
    var timeZone: ZoneId? = null
        protected set

    companion object {
        const val MIN_NICKNAME_LENGTH = DisplayNamePolicy.MIN_LENGTH
        const val MAX_NICKNAME_LENGTH = DisplayNamePolicy.MAX_LENGTH
        const val MAX_RAW_NICKNAME_LENGTH = DisplayNamePolicy.MAX_RAW_LENGTH
        const val SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT = "uk_users_social_account"
        const val NICKNAME_UNIQUE_CONSTRAINT = "uk_users_nickname"

        fun create(
            socialProvider: SocialProvider,
            socialId: String,
            nickname: String,
            nicknameKey: String? = null,
        ): User {
            val user = User(socialProvider, socialId, nickname)
            require(nicknameKey == null || nicknameKey == user.nicknameKey) { "닉네임과 비교 키가 일치해야 합니다." }

            return user
        }

        internal fun normalizeAndValidateNickname(
            nickname: String,
        ): String {
            // HTTP 밖에서 호출해도 과도한 원문을 정규화하거나 DB 조회에 사용하지 않는다.
            if (nickname.length > MAX_RAW_NICKNAME_LENGTH) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            // 앞뒤 공백과 중간 연속 공백을 먼저 정리해야 길이와 중복 검사가 같은 값을 기준으로 한다.
            val normalizedNickname = DisplayNamePolicy.normalize(nickname)
            if (!DisplayNamePolicy.hasValidLength(normalizedNickname)) {
                throw CustomException(ErrorCode.NICKNAME_LENGTH)
            }

            // 공통 표시 이름 규칙을 쓰되 닉네임 API의 오류 코드는 그대로 구분한다.
            if (DisplayNamePolicy.containsEmoji(normalizedNickname)) {
                throw CustomException(ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED)
            }
            if (DisplayNamePolicy.containsInvalidCharacters(nickname)) {
                throw CustomException(ErrorCode.NICKNAME_INVALID_CHAR)
            }

            return normalizedNickname
        }

        internal fun createNicknameComparisonKey(
            nickname: String,
        ): String {
            return Normalizer.normalize(nickname, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        }
    }

    // 표시 닉네임과 중복 비교 키를 함께 바꾼다. 이전 이름을 별도로 예약하거나 이력에 남기지 않는다.
    // 서비스가 저장을 커밋하면 다른 회원이 이전 이름을 즉시 사용할 수 있으며 중복은 DB가 막는다.
    fun updateNickname(
        nickname: String,
    ) {
        val normalizedNickname = normalizeAndValidateNickname(nickname)
        val nicknameKey = createNicknameComparisonKey(normalizedNickname)

        this.nickname = normalizedNickname
        this.nicknameKey = nicknameKey
    }

    fun updateTimeZone(
        timeZone: ZoneId,
    ) {
        this.timeZone = timeZone
    }

    // UTC 시각을 이 회원이 있는 곳의 날짜로 바꾼다. 시간대를 정하지 않은 회원은 한국 시간으로 계산한다.
    // 예: 12월 15일 18시(UTC)는 서울 회원에게 12월 16일, 뉴욕 회원에게 12월 15일이다.
    fun toUserLocalDate(
        instant: Instant,
    ): LocalDate {
        return instant.atZone(timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()
    }

    fun completeOnboarding() {
        onboardingCompleted = true
    }
}
