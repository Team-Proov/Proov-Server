package proov.domain.home.enums

// 신규 회원이 이어서 할 온보딩 단계다. 모임 만들기나 참여, 첫 공약 만들기, 첫 인증 남기기 순서로 진행한다.
enum class OnboardingStep {
    JOIN_OR_CREATE_GROUP,
    CREATE_FIRST_PROMISE,
    MAKE_FIRST_VERIFICATION,
}
