package proov.domain.group.component

import org.springframework.stereotype.Component
import proov.domain.group.policy.GroupInviteCodePolicy
import java.security.SecureRandom

// 모임 초대에 사용할 8자리 난수 후보를 만든다. 중복 확인과 발급 이력 저장은 GroupInviteCodeIssuer가 맡는다.
@Component
class InviteCodeGenerator {
    private val secureRandom = SecureRandom()

    fun generate(): String {
        val alphabet = GroupInviteCodePolicy.ALPHABET

        return buildString(GroupInviteCodePolicy.LENGTH) {
            repeat(GroupInviteCodePolicy.LENGTH) {
                append(alphabet[secureRandom.nextInt(alphabet.length)])
            }
        }
    }
}
