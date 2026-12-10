package proov.domain.group.component

import org.springframework.stereotype.Component
import proov.domain.group.policy.GroupInviteCodePolicy
import java.security.SecureRandom

@Component
class InviteCodeGenerator {
    private val secureRandom = SecureRandom()

    fun generate(): String {
        return buildString(GroupInviteCodePolicy.LENGTH) {
            repeat(GroupInviteCodePolicy.LENGTH) {
                append(GroupInviteCodePolicy.ALPHABET[secureRandom.nextInt(GroupInviteCodePolicy.ALPHABET.length)])
            }
        }
    }
}
