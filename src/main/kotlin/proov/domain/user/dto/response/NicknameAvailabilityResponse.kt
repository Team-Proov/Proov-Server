package proov.domain.user.dto.response


class NicknameAvailabilityResponse private constructor(
    val available: Boolean,
) {
    companion object {
        fun of(
            available: Boolean,
        ): NicknameAvailabilityResponse {
            return NicknameAvailabilityResponse(available)
        }
    }
}
