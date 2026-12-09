package proov.domain.verification.dto.request

import jakarta.validation.constraints.NotBlank
import org.hibernate.validator.constraints.CodePointLength
import proov.domain.verification.entity.Verification

class CreateVerificationRequest(content: String) {
    @field:NotBlank
    @field:CodePointLength(
        min = Verification.MIN_CONTENT_LENGTH,
        max = Verification.MAX_CONTENT_LENGTH,
    )
    val content = content.trim()
}
