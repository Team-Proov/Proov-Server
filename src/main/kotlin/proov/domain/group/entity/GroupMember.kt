package proov.domain.group.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.SQLDelete
import proov.domain.group.enums.GroupMemberRole
import proov.global.common.entity.BaseEntity

@Entity
@Table(
    name = "group_members",
    comment = "모임 참여",
    indexes = [
        // 표현식 인덱스로 선언해야 Hibernate가 WHERE를 지원하지 않는 UNIQUE 테이블 제약으로 바꾸지 않는다.
        Index(
            columnList = "(group_id), user_id",
            unique = true,
            options = "WHERE deleted_at IS NULL",
        ),
        Index(
            columnList = "(group_id)",
            unique = true,
            options = "WHERE deleted_at IS NULL AND role = 'OWNER'",
        ),
        Index(columnList = "user_id, created_at DESC, id DESC"),
        Index(columnList = "group_id, created_at DESC, id DESC"),
    ],
)
@SQLDelete(sql = "UPDATE group_members SET deleted_at = statement_timestamp(), updated_at = statement_timestamp() WHERE id = ?")
class GroupMember(
    @Column(
        nullable = false,
        length = 13,
        updatable = false,
        comment = "모임 IDX",
    )
    val groupId: String,

    @Column(
        nullable = false,
        length = 13,
        updatable = false,
        comment = "회원 IDX",
    )
    val userId: String,

    @Enumerated(EnumType.STRING)
    @Column(
        nullable = false,
        length = 10,
        updatable = false,
        comment = "모임 역할",
    )
    val role: GroupMemberRole,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(
        length = 13,
        comment = "모임 참여 IDX",
    )
    lateinit var id: String
        protected set

    companion object {
        fun create(
            groupId: String,
            userId: String,
            role: GroupMemberRole = GroupMemberRole.MEMBER,
        ): GroupMember {
            return GroupMember(
                groupId = groupId,
                userId = userId,
                role = role,
            )
        }
    }
}
