package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.home.enums.OnboardingStep

class OnboardingResponse private constructor(
    @field:Schema(description = "모임 참여, 공약 만들기, 첫 인증을 모두 마쳤는지 여부")
    val isOnboardingCompleted: Boolean,

    @field:Schema(description = "이어서 안내할 온보딩 단계. 온보딩을 마쳤으면 null")
    val nextOnboardingStep: OnboardingStep?,
) {
    companion object {
        fun of(
            nextOnboardingStep: OnboardingStep?,
        ): OnboardingResponse {
            val isOnboardingCompleted = nextOnboardingStep == null

            return OnboardingResponse(isOnboardingCompleted, nextOnboardingStep)
        }
    }
}
