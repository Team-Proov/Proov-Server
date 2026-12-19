package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.cheer.enums.CheerType

// 인증 한 건이 받은 응원을 유형별로 센 값이다.
// 응원이 없는 인증은 LEFT JOIN 때문에 유형이 null이고 건수가 0인 행 하나로 조회된다.
data class VerificationCheerCountProjection @QueryProjection constructor(
    val cheerType: CheerType?,
    val count: Long,

    // 이 유형 중 조회한 회원이 보낸 건수다.
    val viewerCount: Long,
)
