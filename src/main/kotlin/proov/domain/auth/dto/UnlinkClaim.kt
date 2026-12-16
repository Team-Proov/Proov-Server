package proov.domain.auth.dto

import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.user.enums.SocialProvider

// 한 작업자가 임대한 연결 해제 작업이다. 트랜잭션 밖에서 외부 제공자를 호출하는 데 필요한 값만 엔티티에서 옮겨 담는다.
class UnlinkClaim private constructor(
    val taskId: String,

    // 임대를 구분하는 값이다. 결과를 기록할 때 대조해, 임대가 만료된 작업자가 새 작업자의 결과를 덮어쓰지 못하게 한다.
    val leaseToken: String,
    val provider: SocialProvider,
    val socialId: String,
    val appleCredential: AppleCredential?,
) {
    companion object {
        fun from(
            task: SocialUnlinkTask,
            leaseToken: String,
        ): UnlinkClaim {
            val appleCredential = task.encryptedRefreshToken?.let { AppleCredential.of(task.clientId, it) }

            return UnlinkClaim(task.id, leaseToken, task.provider, task.socialId, appleCredential)
        }
    }
}
