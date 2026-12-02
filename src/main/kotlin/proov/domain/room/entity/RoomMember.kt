package proov.domain.room.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.SQLDelete
import proov.domain.room.enums.RoomMemberRole
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.canonicalTsid

/** 회원과 모임의 다대다 관계를 풀며, 가입 시각은 베이스의 createdAt을 사용한다. */
@Entity
@Table(
    name = "room_members",
    comment = "모임 참여",
    indexes = [
        // 표현식 인덱스로 선언해야 Hibernate가 WHERE를 지원하지 않는 UNIQUE 테이블 제약으로 바꾸지 않는다.
        Index(columnList = "(room_id), user_id", unique = true, options = "WHERE deleted_at IS NULL"),
        Index(columnList = "(room_id)", unique = true, options = "WHERE deleted_at IS NULL AND role = 'OWNER'"),
        Index(columnList = "user_id, created_at DESC, id DESC"),
        Index(columnList = "room_id, created_at DESC, id DESC"),
    ],
)
@SQLDelete(sql = "UPDATE room_members SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
class RoomMember protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "모임 IDX")
    val roomId: String,
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "회원 IDX")
    val userId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false, comment = "모임 역할")
    val role: RoomMemberRole,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "모임 참여 IDX")
    lateinit var id: String
        protected set

    companion object {
        fun create(
            roomId: String,
            userId: String,
            role: RoomMemberRole = RoomMemberRole.MEMBER,
        ): RoomMember {
            return RoomMember(
                roomId = canonicalTsid(roomId),
                userId = canonicalTsid(userId),
                role = role,
            )
        }
    }
}
