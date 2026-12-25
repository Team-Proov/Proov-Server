package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.home.enums.OnboardingStep

class OnboardingResponse private constructor(
    @field:Schema(description = "모임 참여, 공약 만들기, 첫 인증을 모두 마쳤는지 여부")
    val isOnboardingCompleted: Boolean,

    @field:Schema(description = "이어서 안내할 온보딩 단계. 온보딩을 마쳤으면 null")
    val nextOnboardingStep: OnboardingStep?,

    @field:Schema(description = "[인증하러 가기]를 누르면 인증 화면에서 열 공약 ID. MAKE_FIRST_VERIFICATION 단계에만 있고 나머지는 null")
    val verificationPromiseId: String?,
) {
    companion object {
        fun completed(): OnboardingResponse {
            return OnboardingResponse(
                isOnboardingCompleted = true,
                nextOnboardingStep = null,
                verificationPromiseId = null,
            )
        }

        fun of(
            nextOnboardingStep: OnboardingStep,
            verificationPromiseId: String? = null,
        ): OnboardingResponse {
            return OnboardingResponse(
                isOnboardingCompleted = false,
                nextOnboardingStep = nextOnboardingStep,
                verificationPromiseId = verificationPromiseId,
            )
        }
    }
}
