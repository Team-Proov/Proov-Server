package proov.domain.verification.dto.request

import org.hibernate.validator.constraints.CodePointLength
import proov.domain.verification.entity.Verification
import java.util.UUID

class CreateVerificationRequest(
    content: String? = null,
    val photoId: UUID? = null,
) {
    @field:CodePointLength(min = Verification.MIN_CONTENT_LENGTH, max = Verification.MAX_CONTENT_LENGTH)
    val content = content?.trim()
}
