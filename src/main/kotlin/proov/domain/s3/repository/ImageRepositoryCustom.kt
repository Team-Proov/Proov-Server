package proov.domain.s3.repository

import java.time.Instant

// 공약 삭제와 참여 종료 시 해당 인증에 연결된 사진만 한 번에 분리한다.
interface ImageRepositoryCustom {
    fun discardGroupMemberVerificationImages(
        groupMemberIds: Collection<String>,
        discardedAt: Instant,
    )

    fun discardPromiseVerificationImages(
        promiseId: String,
        discardedAt: Instant,
    )
}
