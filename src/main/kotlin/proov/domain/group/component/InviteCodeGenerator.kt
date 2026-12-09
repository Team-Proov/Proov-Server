package proov.domain.group.component

import org.springframework.stereotype.Component
import proov.domain.group.model.GroupInviteCode
import java.security.SecureRandom

@Component
class InviteCodeGenerator {
    private val secureRandom = SecureRandom()

    fun generate(): String {
        return buildString(GroupInviteCode.LENGTH) {
            repeat(GroupInviteCode.LENGTH) {
                append(GroupInviteCode.ALPHABET[secureRandom.nextInt(GroupInviteCode.ALPHABET.length)])
            }
        }
    }
}
