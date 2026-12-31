package proov.domain.user.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.DynamicUpdate
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseEntity
import proov.global.common.time.TimeZones
import proov.global.common.validation.DisplayNamePolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.text.Normalizer
import java.time.Duration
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
// 첫 인증의 온보딩 완료처럼 잠그지 않고 읽은 회원을 고칠 때, 그사이 다른 요청이 바꾼 시간대를 옛 값으로 덮지 않도록 바뀐 컬럼만 저장한다.
@DynamicUpdate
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

    @Column(nullable = false, comment = "소셜 계정 ID")
    var socialId: String = socialId
        protected set

    @Column(nullable = false, length = DisplayNamePolicy.MAX_STORAGE_LENGTH, comment = "닉네임")
    var nickname: String = normalizeAndValidateNickname(nickname)
        protected set

    @Column(nullable = false, length = 512, comment = "닉네임 비교 키")
    var nicknameKey: String = createNicknameComparisonKey(this.nickname)
        protected set

    // 첫 인증까지 끝낸 사실을 남겨 모임을 나간 뒤에도 온보딩을 다시 표시하지 않게 한다.
    @Column(nullable = false, comment = "온보딩 완료 여부")
    var onboardingCompleted: Boolean = false
        protected set

    // 가입하거나 프로필을 수정할 때 앱이 보낸 기기 시간대다.
    @Column(comment = "회원의 현지 시간대")
    var timeZone: ZoneId? = null
        protected set

    // 지난 날짜에 인증하려고 시간대를 오가는 것을 막는 기준이다. 가입할 때 정한 시간대는 변경이 아니므로 비워 둔다.
    @Column(comment = "시간대를 마지막으로 바꾼 시각")
    var timeZoneChangedAt: Instant? = null
        protected set

    // 앱에 알리는 시간대와 서버가 오늘 날짜를 계산하는 기준을 일치시킨다.
    val effectiveTimeZone: ZoneId
        get() = timeZone ?: TimeZones.DEFAULT_USER_ZONE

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

    // 가입 시 처음 저장하는 시간대는 변경 간격의 적용 대상에서 제외한다.
    fun updateTimeZone(
        timeZone: ZoneId,
    ) {
        this.timeZone = timeZone
    }

    // 가입한 뒤의 시간대 변경이다. 지금 날짜 계산에 쓰는 시간대와 다른 시간대 이름으로 바꿀 때 변경 시각을 남긴다.
    // 시간대가 없던 회원이 이미 적용받던 기본 시간대를 저장하는 것은 변경으로 세지 않는다.
    fun changeTimeZone(
        timeZone: ZoneId,
        changedAt: Instant,
    ) {
        if (timeZone != effectiveTimeZone) {
            timeZoneChangedAt = changedAt
        }

        updateTimeZone(timeZone)
    }

    // 시간대를 다시 바꿀 수 있는 시각이다. 가입 후 바꾼 적이 없으면 제한이 없어 null이다.
    fun getNextTimeZoneChangeableAt(
        changeInterval: Duration,
    ): Instant? {
        return timeZoneChangedAt?.plus(changeInterval)
    }

    // UTC 시각을 이 회원이 있는 곳의 날짜로 바꾼다. 시간대를 정하지 않은 회원은 한국 시간으로 계산한다.
    // 예: 12월 15일 18시(UTC)는 서울 회원에게 12월 16일, 뉴욕 회원에게 12월 15일이다.
    fun toUserLocalDate(
        instant: Instant,
    ): LocalDate {
        return instant.atZone(effectiveTimeZone).toLocalDate()
    }

    fun completeOnboarding() {
        onboardingCompleted = true
    }
}
