package proov.domain.s3.enums

// 사진 한 장이 거치는 단계다. DISCARDED에서는 다른 상태로 돌아가지 않는다.
enum class PhotoStatus {
    // 사진 ID만 예약했고 S3에 객체가 있는지 아직 확인하지 않았다.
    PENDING,

    // S3에 객체가 있는 것을 확인했다. 대상에 연결할 수 있다.
    UPLOADED,

    // 기한이 지났거나 대상에서 분리됐거나 업로드 검증에 실패했다. 정리 작업이 객체와 행을 지운다.
    DISCARDED,
}
