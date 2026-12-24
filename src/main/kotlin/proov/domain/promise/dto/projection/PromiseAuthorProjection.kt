package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection

// 공약 작성자의 회원 ID와 닉네임이다. 인증 내역 카드에 작성자 이름과 내 인증 여부를 보여줄 때 쓴다.
data class PromiseAuthorProjection @QueryProjection constructor(
    val userId: String,
    val nickname: String,
)
