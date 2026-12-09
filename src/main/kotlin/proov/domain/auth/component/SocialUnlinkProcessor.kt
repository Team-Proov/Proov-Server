package proov.domain.auth.component

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.client.KakaoOAuthClient
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.service.SocialUnlinkService
import proov.domain.user.enums.SocialProvider

// 외부 호출은 작업 선점 트랜잭션이 끝난 뒤 실행한다. 여러 인스턴스도 DB 임대로 중복을 제한한다.
@Component
class SocialUnlinkProcessor(
    private val service: SocialUnlinkService,
    private val appleClient: AppleOAuthClient,
    private val kakaoClient: KakaoOAuthClient,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        fixedDelayString = "\${proov.auth.unlink-retry-delay:30s}",
        initialDelayString = "\${proov.auth.unlink-retry-delay:30s}",
    )
    fun retryPending() {
        service.readyTaskIds().forEach { process(it) }
    }

    fun processAfterWithdrawal(
        taskIds: List<String>,
    ): RevocationStatus {
        // 즉시 처리하는 작업은 하나로 제한하고, 응답은 다른 작업자가 반영한 결과까지 포함한다.
        process(taskIds.first())

        return try {
            service.revocationStatus(taskIds)
        } catch (exception: Exception) {
            // 탈퇴는 이미 커밋됐고 작업 완료를 확인하지 못했으므로 대기로 응답한다.
            log.warn("연결 해제 결과 조회 실패. type={}", exception.javaClass.simpleName)
            RevocationStatus.PENDING
        }
    }

    fun process(
        taskId: String,
    ) {
        val claim = try {
            service.claim(taskId)
        } catch (exception: Exception) {
            log.warn("연결 해제 작업 선점 실패. type={}", exception.javaClass.simpleName)
            return
        } ?: return
        try {
            when (claim.provider) {
                SocialProvider.APPLE -> appleClient.revoke(
                    claim.socialId,
                    requireNotNull(claim.appleCredential),
                )

                SocialProvider.KAKAO -> kakaoClient.unlink(claim.socialId)

                SocialProvider.GOOGLE -> error("Google 연결 해제 작업은 지원하지 않습니다.")
            }
            service.complete(claim)
        } catch (exception: Exception) {
            // 탈퇴는 이미 커밋됐다. 연결 해제 실패는 남은 작업으로 재시도하며 토큰과 응답 원문은 기록하지 않는다.
            log.warn(
                "소셜 연결 해제 재시도 대기. taskId={} provider={} type={}",
                claim.taskId,
                claim.provider,
                exception.javaClass.simpleName,
            )
            runCatching {
                service.retryLater(claim, exception.javaClass.name)
            }.onFailure {
                log.warn("연결 해제 재시도 갱신 실패. 임대 만료 후 재시도합니다.")
            }
        }
    }
}
