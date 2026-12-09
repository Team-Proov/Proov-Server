package proov.domain.group.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CheckConstraint
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import jakarta.validation.constraints.Pattern
import org.hibernate.annotations.SQLDelete
import proov.domain.group.model.GroupInviteCode
import proov.domain.group.validation.ValidGroupName
import proov.global.common.entity.BaseEntity
import java.text.Normalizer
import java.time.Instant

@Entity(name = "ProovGroup")
@Table(
    name = Group.TABLE_NAME,
    comment = "모임",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_rooms_invite_code", columnNames = ["invite_code"]),
    ],
    check = [CheckConstraint(constraint = "capacity between ${Group.MIN_CAPACITY} and ${Group.MAX_CAPACITY}")],
)
@SQLDelete(sql = "UPDATE ${Group.TABLE_NAME} SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
class Group protected constructor(
    name: String,

    inviteCode: String,
    capacity: Int,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "모임 IDX")
    lateinit var id: String
        protected set

    @field:ValidGroupName
    @Column(nullable = false, length = MAX_NAME_STORAGE_LENGTH, comment = "모임 이름")
    var name: String = name
        protected set

    // PK와 마찬가지로 유니크 제약이 조회 인덱스도 생성하므로 같은 인덱스를 추가하지 않는다.
    @field:Pattern(regexp = GroupInviteCode.PATTERN)
    @Column(nullable = false, updatable = false, comment = "초대 코드")
    val inviteCode: String = inviteCode

    @Column(nullable = false, comment = "모임 정원")
    var capacity: Int = capacity
        protected set

    @Column(comment = "모임 종료 일시")
    var endedAt: Instant? = null
        protected set

    companion object {
        const val TABLE_NAME = "rooms"

        const val MIN_NAME_LENGTH = 1
        const val MAX_NAME_LENGTH = 15
        const val MAX_NAME_STORAGE_LENGTH = 120
        const val MIN_CAPACITY = 1
        const val MAX_CAPACITY = 10
        const val DEFAULT_CAPACITY = MIN_CAPACITY

        private val SPACES = Regex("[\\p{Zs}]+")

        internal fun normalizeName(
            name: String,
        ): String {
            return Normalizer.normalize(
                name.trim().replace(SPACES, " "),
                Normalizer.Form.NFC,
            )
        }
        fun create(
            name: String,
            inviteCode: String,
            capacity: Int = DEFAULT_CAPACITY,
        ): Group {
            // 정원은 저장 가능한 모임 상태의 범위다. 현재 잔여 자리와 가입 가능 여부는 서비스에서 판단한다.
            require(capacity in MIN_CAPACITY..MAX_CAPACITY) { "모임 정원은 ${MIN_CAPACITY}명 이상 ${MAX_CAPACITY}명까지입니다." }

            return Group(
                name = normalizeName(name),
                inviteCode = inviteCode,
                capacity = capacity,
            )
        }
    }

    // 동시에 종료할 수 있는 호출부는 모임 행을 먼저 잠가 최초 종료 시각을 보존한다.
    fun markAsEnded(
        endedAt: Instant,
    ) {
        if (this.endedAt == null) {
            this.endedAt = endedAt
        }
    }
}
