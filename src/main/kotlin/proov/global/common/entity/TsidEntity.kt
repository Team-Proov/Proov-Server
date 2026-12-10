package proov.global.common.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass

// 13자리 TSID를 기본 키로 쓰는 엔티티가 선택해 상속한다.
@MappedSuperclass
abstract class TsidEntity : BaseEntity() {
    // Hibernate가 persist할 때 할당한다. 서비스는 저장한 엔티티의 ID를 읽을 수 있다.
    @Id
    @Tsid
    @Column(length = 13, comment = "IDX")
    lateinit var id: String
        protected set
}
