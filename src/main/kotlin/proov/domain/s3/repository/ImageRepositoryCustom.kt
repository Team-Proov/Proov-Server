package proov.domain.s3.repository

import java.time.Instant

// 공약 삭제 트랜잭션에서 연결된 인증 사진만 한꺼번에 분리한다.
interface ImageRepositoryCustom {
    fun discardPromiseVerificationImages(
        promiseId: String,
        discardedAt: Instant,
    )
}
