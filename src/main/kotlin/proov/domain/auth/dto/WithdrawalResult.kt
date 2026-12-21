package proov.domain.auth.dto

import proov.domain.auth.entity.SocialUnlinkTask

// 탈퇴 트랜잭션이 커밋한 결과다. AuthFacade가 트랜잭션 밖에서 소셜 연결 해제를 시도하는 데 필요한 값만 담는다.
class WithdrawalResult private constructor(
    val unlinkTaskIds: List<String>,

    // 저장한 Apple 재발급 토큰이 없어 서버가 연결을 해제할 수 없는 경우다. 이때는 연결 해제 작업을 남기지 않는다.
    val isManualRevocationRequired: Boolean,
) {
    companion object {
        fun of(
            unlinkTasks: List<SocialUnlinkTask>,
            isManualRevocationRequired: Boolean,
        ): WithdrawalResult {
            val unlinkTaskIds = unlinkTasks.map { it.id }

            return WithdrawalResult(unlinkTaskIds, isManualRevocationRequired)
        }
    }
}
