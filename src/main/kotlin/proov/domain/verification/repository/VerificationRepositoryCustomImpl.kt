package proov.domain.verification.repository

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import proov.domain.verification.model.VerificationCursor

@Repository
class VerificationRepositoryCustomImpl(private val entityManager: EntityManager) : VerificationRepositoryCustom {
    override fun findPromiseRecords(
        promiseId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        return findRecords(
            "v.promiseId = :scopeId",
            promiseId,
            cursor,
            limit,
        )
    }

    override fun findUserRecords(
        userId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        return findRecords(
            "m.userId = :scopeId",
            userId,
            cursor,
            limit,
        )
    }

    private fun findRecords(
        scopePredicate: String,
        scopeId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        // 작성자, 공약과 모임을 한 번에 읽는다. 엔티티 조회 조건이 탈퇴한 참여와 삭제된 기록도 제외한다.
        val statement = buildString {
            append(
                """
                select v.id, p.id, p.title, g.id, g.name, v.content, v.verifiedAt, u.timeZone
                from Verification v join Promise p on p.id = v.promiseId
                join GroupMember m on m.id = p.groupMemberId
                join Group g on g.id = m.groupId
                join User u on u.id = m.userId
                where
                """.trimIndent(),
            )
            append(" ").append(scopePredicate)
            if (cursor != null) {
                append(" and (v.verifiedAt, v.id) < (:beforeTime, :beforeId)")
            }
            append(" order by v.verifiedAt desc, v.id desc")
        }
        val query = entityManager.createQuery(
            statement,
            VerificationRecord::class.java,
        )
            .setParameter(
                "scopeId",
                scopeId,
            )
            .setMaxResults(limit)
        if (cursor != null) {
            query.setParameter(
                "beforeTime",
                cursor.verifiedAt,
            )
            query.setParameter(
                "beforeId",
                cursor.verificationId,
            )
        }

        return query.resultList
    }
}
