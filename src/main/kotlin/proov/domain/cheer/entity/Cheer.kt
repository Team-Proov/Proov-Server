package proov.domain.cheer.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.SQLDelete
import proov.domain.cheer.enums.CheerType
import proov.domain.verification.entity.Verification
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.canonicalTsid

@Entity
@Table(
    name = "cheers",
    comment = "응원",
    indexes = [
        Index(columnList = "sender_user_id, pledge_id"),
        Index(columnList = "pledge_id, type, created_at DESC, id DESC"),
        Index(columnList = "verification_id, created_at DESC, id DESC", options = "WHERE verification_id IS NOT NULL"),
    ],
)
@SQLDelete(sql = "UPDATE cheers SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
class Cheer protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "보낸 회원 IDX")
    val senderUserId: String,
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "공약 IDX")
    val pledgeId: String,
    @Column(length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "인증 IDX")
    val verificationId: String?,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false, comment = "응원 종류")
    val type: CheerType,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "응원 IDX")
    lateinit var id: String
        protected set

    companion object {
        fun forPledge(
            senderUserId: String,
            pledgeId: String,
            type: CheerType,
        ): Cheer {
            return Cheer(
                senderUserId = canonicalTsid(senderUserId),
                pledgeId = canonicalTsid(pledgeId),
                verificationId = null,
                type = type,
            )
        }

        fun forVerification(
            senderUserId: String,
            verification: Verification,
            type: CheerType,
        ): Cheer {
            // 인증의 공약을 직접 가져와 서로 다른 공약과 인증이 연결되는 조합을 막는다.
            return Cheer(
                senderUserId = canonicalTsid(senderUserId),
                pledgeId = verification.pledgeId,
                verificationId = verification.id,
                type = type,
            )
        }
    }
}
