package proov.domain.room.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CheckConstraint
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.SQLDelete
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.normalizedTitle
import java.time.Instant
import java.util.Locale

@Entity
@Table(
    name = "rooms",
    comment = "모임",
    check = [CheckConstraint(constraint = "capacity between 1 and 10")],
)
@SQLDelete(sql = "UPDATE rooms SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
class Room protected constructor(
    name: String,
    inviteCode: String,
    capacity: Int,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "모임 IDX")
    lateinit var id: String
        protected set

    @Column(nullable = false, length = 120, comment = "모임 이름")
    var name: String = name
        protected set

    // PK와 마찬가지로 유니크 제약이 조회 인덱스도 생성하므로 같은 인덱스를 추가하지 않는다.
    @Column(nullable = false, unique = true, updatable = false, comment = "초대 코드")
    val inviteCode: String = inviteCode

    @Column(nullable = false, comment = "모임 정원")
    var capacity: Int = capacity
        protected set

    @Column(comment = "모임 종료 일시")
    var endedAt: Instant? = null
        protected set

    fun end(
        endedAt: Instant,
    ) {
        // 중복 종료 요청이 최초 종료 시각을 바꾸지 않게 한다.
        if (this.endedAt == null) {
            this.endedAt = endedAt
        }
    }

    companion object {
        fun create(
            name: String,
            inviteCode: String,
            capacity: Int = 1,
        ): Room {
            val normalizedInviteCode = inviteCode.trim().uppercase(Locale.ROOT)
            require(normalizedInviteCode.isNotBlank() && normalizedInviteCode.length <= 255) { "초대 코드가 필요합니다." }
            require(capacity in 1..10) { "모임 정원은 1명 이상 10명까지입니다." }
            return Room(
                name = normalizedTitle(name),
                inviteCode = normalizedInviteCode,
                capacity = capacity,
            )
        }
    }
}
