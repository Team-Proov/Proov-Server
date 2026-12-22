package proov.domain.s3.enums

// 사진을 연결하는 대상의 종류다. 대상 ID는 순서대로 회원, 모임, 인증의 ID다.
enum class ImageTargetType {
    PROFILE,
    GROUP_COVER,
    VERIFICATION,
}
