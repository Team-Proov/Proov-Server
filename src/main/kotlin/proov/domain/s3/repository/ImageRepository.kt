package proov.domain.s3.repository

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import java.time.Instant

interface ImageRepository : JpaRepository<Image, String>, ImageRepositoryCustom {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select image from Image image where image.id = :imageId")
    fun findByIdForUpdate(
        imageId: String,
    ): Image?

    // 여러 대상의 사진을 한 번에 읽는다. ID가 발급 순서이므로 대상 안에서는 올린 순서로 정렬된다.
    fun findByTargetTypeAndTargetIdInOrderById(
        targetType: ImageTargetType,
        targetIds: Collection<String>,
    ): List<Image>

    // 작성자 프로필과 인증 사진처럼 두 종류를 한 번에 읽는다. 서로 다른 종류의 같은 ID를 섞지 않도록 각각 범위를 좁힌다.
    @Query(
        """
            select image from Image image
            where (image.targetType = :firstType and image.targetId in :firstIds)
               or (image.targetType = :secondType and image.targetId in :secondIds)
        """,
    )
    fun findImagesByTargetTypes(
        firstType: ImageTargetType,
        firstIds: Collection<String>,
        secondType: ImageTargetType,
        secondIds: Collection<String>,
    ): List<Image>

    // 이전 배치가 S3에서 삭제하지 못한 사진은 다음 실행에 다시 시도하고 이번에는 그다음 ID부터 조회한다.
    @Query(
        """
            select image from Image image
            where image.status = :status and image.issuedAt <= :issuedBefore
              and image.id > coalesce(:afterId, '')
            order by image.id
        """,
    )
    fun findDiscardedBatch(
        status: ImageStatus,
        issuedBefore: Instant,
        afterId: String?,
        limit: Limit,
    ): List<Image>

    // JPQL 일괄 갱신으로는 행 잠금과 건수 제한을 함께 지정할 수 없어 PostgreSQL의 SKIP LOCKED를 쓴다.
    // 사진을 연결 중인 행은 건너뛰고 한 배치만 커밋까지 잠근다. 감사 리스너를 거치지 않아 수정 시각도 직접 기록한다.
    @Modifying
    @Query(
        value = """
            update images
            set status = 'DISCARDED', updated_at = :discardedAt
            where id in (
                select id from images
                where target_id is null and status <> 'DISCARDED' and issued_at <= :issuedBefore
                order by issued_at, id
                limit :batchSize
                for update skip locked
            )
        """,
        nativeQuery = true,
    )
    fun discardExpiredBatch(
        issuedBefore: Instant,
        discardedAt: Instant,
        batchSize: Int,
    ): Int
}
