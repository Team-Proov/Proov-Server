package proov.domain.home.enums

// 신규 회원이 홈에서 이어서 할 온보딩 단계다. 모임 참여, 공약 만들기, 첫 인증 순서로 진행한다.
enum class OnboardingStep {
    JOIN_GROUP,
    CREATE_PROMISE,
    VERIFY_PROMISE,
}
