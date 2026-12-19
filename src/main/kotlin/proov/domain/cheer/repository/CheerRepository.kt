package proov.domain.cheer.repository

import java.time.LocalDate
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import proov.domain.cheer.entity.Cheer

interface CheerRepository : JpaRepository<Cheer, String>, CheerRepositoryCustom {
    // 주어진 공약 중 그 날짜에 직접 응원을 보낸 공약의 ID다. 전송을 막는 유니크 제약과 같은 날짜를 본다.
    @Query(
        "select cheer.promiseId from Cheer cheer " +
            "where cheer.senderUserId = :senderUserId and cheer.promiseId in :promiseIds and cheer.promiseCheerDate = :promiseCheerDate",
    )
    fun findCheeredPromiseIds(
        senderUserId: String,
        promiseIds: List<String>,
        promiseCheerDate: LocalDate,
    ): Set<String>

    // 주어진 인증 중 응원을 보낸 적이 있는 인증의 ID다. 인증 응원은 한 번뿐이라 날짜를 보지 않는다.
    @Query("select distinct cheer.verificationId from Cheer cheer where cheer.senderUserId = :senderUserId and cheer.verificationId in :verificationIds")
    fun findCheeredVerificationIds(
        senderUserId: String,
        verificationIds: List<String>,
    ): Set<String>
}
