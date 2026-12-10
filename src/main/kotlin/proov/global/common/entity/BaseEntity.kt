package proov.global.common.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import org.hibernate.annotations.SQLRestriction
import java.time.Instant

/**
 * 삭제 대상 엔티티는 별도로 @SQLDelete를 선언해 물리 삭제를 막는다.
 */
@MappedSuperclass
@SQLRestriction("deleted_at is null")
abstract class BaseEntity : BaseCreatedEntity() {

    // Hibernate가 persist할 때 TSID를 발급한다. 애플리케이션은 발급된 ID를 읽기만 한다.
    @Id
    @Tsid
    @Column(length = 13, comment = "IDX")
    lateinit var id: String
        protected set

    @Column(insertable = false, updatable = false, comment = "삭제 일시")
    var deletedAt: Instant? = null
        protected set
}
