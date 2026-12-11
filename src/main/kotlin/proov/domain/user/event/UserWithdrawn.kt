package proov.domain.user.event

// 계정 탈퇴 트랜잭션에서 발행해 다른 도메인이 이 회원의 참여와 첨부 파일을 함께 정리할 수 있게 한다.
data class UserWithdrawn(val userId: String)
