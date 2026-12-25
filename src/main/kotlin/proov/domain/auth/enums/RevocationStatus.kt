package proov.domain.auth.enums

// 회원탈퇴 응답으로 앱에 알리는 소셜 연결 해제 상태다. 어느 값이든 탈퇴 자체는 완료된 상태다.
enum class RevocationStatus {
    // 제공자에서 연결 해제까지 끝났다.
    COMPLETED,

    // 해제하지 못한 작업이 남아 있다. 재시도 스케줄러가 실행되는 서버에서만 이어서 재시도한다.
    PENDING,

    // 서버가 해제할 수 없어 회원이 직접 해제하거나 운영자가 확인해야 한다.
    MANUAL_REQUIRED,

    // 서버가 해제할 연결이 없는 제공자다.
    NOT_REQUIRED,
}
