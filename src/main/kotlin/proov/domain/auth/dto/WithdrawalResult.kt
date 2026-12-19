package proov.domain.auth.dto

import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.enums.UnlinkTaskStatus

// 탈퇴 트랜잭션이 커밋한 결과다. AuthFacade가 트랜잭션 밖에서 소셜 연결 해제를 시도하는 데 필요한 값만 담는다.
class WithdrawalResult private constructor(
    val unlinkTaskIds: List<String>,

    // 저장한 Apple 재발급 토큰이 없어 서버가 연결을 해제할 수 없는 경우다.
    val isManualRevocationRequired: Boolean,
) {
    companion object {
        fun from(
            unlinkTasks: List<SocialUnlinkTask>,
        ): WithdrawalResult {
            val unlinkTaskIds = unlinkTasks.map { it.id }
            val isManualRevocationRequired = unlinkTasks.any { it.status == UnlinkTaskStatus.MANUAL_REQUIRED }

            return WithdrawalResult(unlinkTaskIds, isManualRevocationRequired)
        }
    }
}
