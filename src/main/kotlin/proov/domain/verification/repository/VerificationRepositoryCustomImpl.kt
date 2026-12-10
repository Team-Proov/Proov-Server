package proov.domain.verification.repository

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import proov.domain.verification.dto.response.SentVerificationCheer
import proov.domain.verification.model.VerificationCursor
import java.time.Instant

@Repository
class VerificationRepositoryCustomImpl(private val entityManager: EntityManager) : VerificationRepositoryCustom {
    override fun countForResult(
        promiseId: String,
        startOfDay: Instant,
        startOfNextDay: Instant,
    ): VerificationCounts {
        return entityManager.createQuery(
            """
            select count(v.id), count(case when v.verifiedAt >= :start and v.verifiedAt < :end then 1 end)
            from Verification v where v.promiseId = :promiseId
            """.trimIndent(),
            VerificationCounts::class.java,
        ).setParameter("promiseId", promiseId)
            .setParameter("start", startOfDay)
            .setParameter("end", startOfNextDay)
            .singleResult
    }

    override fun findVisibleRecord(
        verificationId: String,
        viewerId: String,
    ): VerificationRecord? {
        return entityManager.createQuery(
            RECORD_SELECT + """
            where v.id = :id and exists (
                select 1 from GroupMember viewer where viewer.groupId = g.id and viewer.userId = :viewerId
            )
            """.trimIndent(),
            VerificationRecord::class.java,
        ).setParameter("id", verificationId)
            .setParameter("viewerId", viewerId)
            .resultList.singleOrNull()
    }

    override fun findLastCheerByViewer(
        verificationId: String,
        viewerId: String,
    ): SentVerificationCheer? {
        // 같은 공약의 다른 인증이나 공약 자체에 보낸 응원이 버튼 상태에 섞이지 않도록 인증 ID를 사용한다.
        return entityManager.createQuery(
            """
            select c.type, c.createdAt from Cheer c
            where c.verificationId = :verificationId and c.senderUserId = :viewerId
            order by c.createdAt desc, c.id desc
            """.trimIndent(),
            SentVerificationCheer::class.java,
        ).setParameter("verificationId", verificationId)
            .setParameter("viewerId", viewerId)
            .setMaxResults(1)
            .resultList.singleOrNull()
    }

    override fun findUserGroups(
        userId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationGroup> {
        // 인증이 있는 공약만 묶고 완료된 공약도 포함한다. 동일한 최신 인증 시각은 공약 ID로 정렬한다.
        val statement = buildString {
            append(
                """
                select p.id, p.title, g.id, g.name, max(v.verifiedAt), count(v.id)
                from Promise p join GroupMember m on m.id = p.groupMemberId
                join User u on u.id = m.userId join Group g on g.id = m.groupId
                join Verification v on v.promiseId = p.id
                where u.id = :userId group by p.id, p.title, g.id, g.name
                """.trimIndent(),
            )
            if (cursor != null) {
                append(" having (max(v.verifiedAt), p.id) < (:beforeTime, :beforeId)")
            }
            append(" order by max(v.verifiedAt) desc, p.id desc")
        }
        val query = entityManager.createQuery(
            statement,
            VerificationGroup::class.java,
        )
            .setParameter("userId", userId)
            .setMaxResults(limit)
        if (cursor != null) {
            query.setParameter("beforeTime", cursor.verifiedAt)
            query.setParameter("beforeId", cursor.id)
        }

        return query.resultList
    }

    override fun findGroupPreviews(
        promiseIds: Collection<String>,
        previewSize: Int,
    ): List<VerificationRecord> {
        // LATERAL로 현재 페이지 각 공약의 최신 기록만 인덱스에서 읽는다.
        return entityManager.createQuery(
            """
            select v.verificationId, p.id, p.title, g.id, g.name, v.content, v.verifiedAt, u.timeZone, u.id, u.nickname
            from Promise p join GroupMember m on m.id = p.groupMemberId
            join User u on u.id = m.userId join Group g on g.id = m.groupId
            join lateral (
                select record.id as verificationId, record.content as content, record.verifiedAt as verifiedAt
                from Verification record where record.promiseId = p.id
                order by record.verifiedAt desc, record.id desc limit :previewSize
            ) v
            where p.id in :promiseIds order by p.id, v.verifiedAt desc, v.verificationId desc
            """.trimIndent(),
            VerificationRecord::class.java,
        ).setParameter("previewSize", previewSize)
            .setParameter("promiseIds", promiseIds)
            .resultList
    }

    override fun countRecordCheers(
        verificationIds: Collection<String>,
    ): List<VerificationCheerRow> {
        return entityManager.createQuery(
            """
            select c.verificationId, c.type, count(c.id) from Cheer c
            join User sender on sender.id = c.senderUserId
            where c.verificationId in :ids group by c.verificationId, c.type
            order by c.verificationId, max(c.createdAt) desc, c.type
            """.trimIndent(),
            VerificationCheerRow::class.java,
        ).setParameter("ids", verificationIds).resultList
    }

    override fun findPromiseRecords(
        promiseId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        return findRecords("v.promiseId = :scopeId", promiseId, cursor, limit)
    }

    override fun findUserRecords(
        userId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        return findRecords("m.userId = :scopeId", userId, cursor, limit)
    }

    private fun findRecords(
        scopePredicate: String,
        scopeId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        // 작성자, 공약과 모임을 한 번에 읽는다. 엔티티 조회 조건이 탈퇴한 참여와 삭제된 기록도 제외한다.
        val statement = buildString {
            append(RECORD_SELECT).append("where ").append(scopePredicate)
            if (cursor != null) {
                append(" and (v.verifiedAt, v.id) < (:beforeTime, :beforeId)")
            }
            append(" order by v.verifiedAt desc, v.id desc")
        }
        val query = entityManager.createQuery(
            statement,
            VerificationRecord::class.java,
        )
            .setParameter("scopeId", scopeId)
            .setMaxResults(limit)
        if (cursor != null) {
            query.setParameter("beforeTime", cursor.verifiedAt)
            query.setParameter("beforeId", cursor.id)
        }

        return query.resultList
    }

    companion object {
        private val RECORD_SELECT = """
            select v.id, p.id, p.title, g.id, g.name, v.content, v.verifiedAt, u.timeZone, u.id, u.nickname
            from Verification v join Promise p on p.id = v.promiseId
            join GroupMember m on m.id = p.groupMemberId join Group g on g.id = m.groupId
            join User u on u.id = m.userId
        """.trimIndent() + " "
    }
}
