package proov.domain.verification.component

import jakarta.persistence.EntityManager
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.event.GroupMemberRecordsRemoved
import proov.domain.promise.event.PromiseDeleted
import proov.domain.s3.enums.PhotoTargetType
import java.time.Clock

// 공약 삭제, 모임 나가기와 내보내기가 커밋될 때만 인증 사진을 공통 S3 삭제 대기열로 넘긴다.
@Component
@Transactional(propagation = Propagation.MANDATORY)
class VerificationPhotoRemovalListener(
    private val entityManager: EntityManager,
    private val clock: Clock,
) {
    @EventListener
    fun removePromisePhotos(
        event: PromiseDeleted,
    ) {
        scheduleDeletion("p.id", event.promiseId)
    }

    @EventListener
    fun removeMemberPhotos(
        event: GroupMemberRecordsRemoved,
    ) {
        scheduleDeletion("p.group_member_id", event.memberId)
    }

    private fun scheduleDeletion(
        scopeColumn: String,
        scopeId: String,
    ) {
        // 모임 내보내기 직전에 소프트 삭제된 인증도 포함해야 한다. 대상 ID를 메모리에 올리지 않고 한 번에 분리한다.
        entityManager.createNativeQuery(
            """
            update stored_photos photo
            set deleting = true, cleanup_after = :now, target_type = null, target_id = null
            from verifications v join promises p on p.id = v.promise_id
            where photo.target_type = :type and photo.target_id = v.id and $scopeColumn = :scopeId
            """.trimIndent(),
        ).setParameter(
            "now",
            clock.instant(),
        )
            .setParameter("type", PhotoTargetType.VERIFICATION.name)
            .setParameter("scopeId", scopeId)
            .executeUpdate()
    }
}
