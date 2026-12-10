package proov.domain.group.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.SQLDelete
import proov.domain.group.model.GroupInviteCode
import proov.domain.group.validation.ValidGroupName
import proov.global.common.entity.BaseEntity
import java.text.Normalizer
import java.time.Instant

@Entity
@Table(
    name = "groups",
    comment = "모임",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_groups_invite_code", columnNames = ["invite_code"]),
    ],
)
@SQLDelete(sql = "UPDATE groups SET deleted_at = statement_timestamp(), updated_at = statement_timestamp() WHERE id = ?")
class Group(
    name: String,
    inviteCode: String,
    capacity: Int = DEFAULT_CAPACITY,
) : BaseEntity() {
    @Column(nullable = false, length = GroupInviteCode.LENGTH, comment = "현재 초대 코드")
    var inviteCode: String = GroupInviteCode.requireValid(inviteCode)
        protected set

    @field:ValidGroupName
    @Column(nullable = false, length = MAX_NAME_STORAGE_LENGTH, comment = "모임 이름")
    var name: String = normalizeName(name)
        protected set

    @Column(nullable = false, comment = "모임 정원")
    var capacity: Int = capacity
        protected set

    @Column(comment = "모임 종료 일시")
    var endedAt: Instant? = null
        protected set

    init {
        require(capacity in MIN_CAPACITY..MAX_CAPACITY) { "모임 정원은 ${MIN_CAPACITY}명 이상 ${MAX_CAPACITY}명까지입니다." }
    }

    companion object {
        const val MIN_NAME_LENGTH = 1
        const val MAX_NAME_LENGTH = 15
        const val MAX_NAME_STORAGE_LENGTH = 120
        const val MIN_CAPACITY = 1
        const val MAX_CAPACITY = 10
        const val DEFAULT_CAPACITY = MIN_CAPACITY

        fun create(
            name: String,
            inviteCode: String,
            capacity: Int = DEFAULT_CAPACITY,
        ): Group {
            return Group(
                name = name,
                inviteCode = inviteCode,
                capacity = capacity,
            )
        }

        // 입력과 저장에 같은 공백·한글 조합 규칙을 적용한다.
        internal fun normalizeName(
            name: String,
        ): String {
            return Normalizer.normalize(
                name.trim().replace(CONSECUTIVE_SPACES, " "),
                Normalizer.Form.NFC,
            )
        }

        private val CONSECUTIVE_SPACES = Regex("[\\p{Zs}]+")
    }

    fun updateInformation(
        name: String,
        capacity: Int,
    ) {
        require(capacity in MIN_CAPACITY..MAX_CAPACITY)
        this.name = normalizeName(name)
        this.capacity = capacity
    }

    // 호출자가 모임 행을 잠그고 새 코드를 확보한 뒤 현재 코드를 교체한다.
    fun replaceInviteCode(
        newInviteCode: String,
    ) {
        require(newInviteCode != inviteCode) { "새 초대 코드는 현재 코드와 달라야 합니다." }
        inviteCode = GroupInviteCode.requireValid(newInviteCode)
    }

    // 종료 요청을 다시 받아도 최초 종료 시각은 바꾸지 않는다.
    // 여러 요청이 동시에 종료할 수 있는 서비스에서는 이 모임 행을 잠근 뒤 호출한다.
    fun markAsEnded(
        endedAt: Instant,
    ) {
        if (this.endedAt == null) {
            this.endedAt = endedAt
        }
    }
}
