package proov.domain.user.dto.response

class NicknameSuggestionResponse private constructor(
    val nickname: String,
) {
    companion object {
        fun of(
            nickname: String,
        ): NicknameSuggestionResponse {
            return NicknameSuggestionResponse(nickname)
        }
    }
}
