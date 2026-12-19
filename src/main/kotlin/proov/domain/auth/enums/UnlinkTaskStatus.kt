package proov.domain.auth.enums

// 소셜 연결 해제 작업의 상태다. 해제에 성공한 작업은 행을 삭제하므로 완료 상태는 두지 않는다.
enum class UnlinkTaskStatus {
    // 스케줄러가 자동으로 다시 시도하는 작업이다.
    PENDING,

    // 자동 시도를 멈춘 작업이다. 확인 전까지 같은 소셜 계정의 로그인과 재가입을 막는다.
    MANUAL_REQUIRED,
}
