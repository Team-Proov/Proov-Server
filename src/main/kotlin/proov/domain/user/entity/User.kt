package proov.domain.user.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.TsidEntity
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.text.Normalizer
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
class User(
    socialProvider: SocialProvider,
    socialId: String,
    nickname: String,
) : TsidEntity() {

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    var socialProvider: SocialProvider = socialProvider
        protected set

    @Column(nullable = false, comment = "소셜 계정 ID")
    var socialId: String = socialId
        protected set

    @Column(nullable = false, length = MAX_NICKNAME_LENGTH, comment = "닉네임")
    var nickname: String = normalizeAndValidateNickname(nickname)
        protected set

    @Column(nullable = false, length = 512, comment = "닉네임 비교 키")
    var nicknameKey: String = createNicknameComparisonKey(this.nickname)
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
        const val MIN_NICKNAME_LENGTH = 1
        const val MAX_NICKNAME_LENGTH = 15
        const val MAX_RAW_NICKNAME_LENGTH = 100
        const val SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT = "uk_users_social_account"
        const val NICKNAME_UNIQUE_CONSTRAINT = "uk_users_nickname"

        val DEFAULT_TIME_ZONE: ZoneId = ZoneId.of("Asia/Seoul")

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
            val normalizedNickname = Normalizer.normalize(
                nickname.trim().replace(WHITESPACE, " "),
                Normalizer.Form.NFC,
            )
            val nicknameLength = normalizedNickname.codePointCount(0, normalizedNickname.length)
            if (nicknameLength !in MIN_NICKNAME_LENGTH..MAX_NICKNAME_LENGTH) {
                throw CustomException(ErrorCode.NICKNAME_LENGTH)
            }

            // 기본 이모지와 키캡은 거절하되 ♥, © 같은 텍스트 기호까지 이모지로 취급하지 않는다.
            if (normalizedNickname.codePoints().anyMatch { Character.isEmojiPresentation(it) || it == 0x20E3 }) {
                throw CustomException(ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED)
            }
            if (UNSAFE_CHARACTERS.containsMatchIn(normalizedNickname) || !VISIBLE_CHARACTER.containsMatchIn(normalizedNickname)) {
                throw CustomException(ErrorCode.NICKNAME_INVALID_CHAR)
            }

            return normalizedNickname
        }

        internal fun createNicknameComparisonKey(
            nickname: String,
        ): String {
            return Normalizer.normalize(nickname, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        }

        private val WHITESPACE = Regex("[\\p{Z}\\s]+")

        // Unicode 15.0 Default_Ignorable 중 C 범주가 아닌 문자와 빈 점자 U+2800도 거절한다.
        // 조용히 제거하면 입력과 표시가 달라지므로, 보이는 이름 뒤에 붙인 경우도 입력 오류로 알린다.
        private val UNSAFE_CHARACTERS = Regex("[\\p{C}\\u034F\\u115F-\\u1160\\u17B4-\\u17B5\\u180B-\\u180F\\u2800\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]")
        private val VISIBLE_CHARACTER = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")
    }

    fun updateTimeZone(
        timeZone: ZoneId,
    ) {
        this.timeZone = timeZone
    }

    fun completeOnboarding() {
        onboardingCompleted = true
    }
}
