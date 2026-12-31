package proov.domain.auth.component

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.client.KakaoOAuthClient
import proov.domain.auth.dto.UnlinkClaim
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.service.SocialUnlinkService
import proov.domain.user.enums.SocialProvider

// 소셜 연결 해제 작업 한 건을 임대하고 외부 제공자를 호출한 뒤 결과를 기록한다. 탈퇴 직후의 첫 시도와 스케줄러의 재시도가 함께 쓴다.
// 이 클래스에는 트랜잭션을 걸지 않는다. 임대와 결과 기록은 SocialUnlinkService의 짧은 트랜잭션으로 나누고,
// 그 사이의 외부 호출이 DB 커넥션을 점유하지 않게 한다. 여러 서버가 같은 작업을 가져가는 것은 DB에 기록한 임대로 막는다.
@Component
class SocialUnlinkProcessor(
    private val socialUnlinkService: SocialUnlinkService,
    private val appleOAuthClient: AppleOAuthClient,
    private val kakaoOAuthClient: KakaoOAuthClient,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 탈퇴 응답을 만들기 전에 연결 해제를 한 번 시도하고, 앱에 알릴 현재 상태를 반환한다.
    fun processAfterWithdrawal(
        taskIds: List<String>,
    ): RevocationStatus {
        // 응답이 길어지지 않도록 바로 시도하는 작업은 하나로 제한한다. 나머지와 실패한 작업은 스케줄러가 이어서 처리한다.
        process(taskIds.first())

        return try {
            socialUnlinkService.getRevocationStatus(taskIds)
        } catch (exception: RuntimeException) {
            // 탈퇴는 이미 커밋됐다. 해제 결과를 확인하지 못했으므로 완료가 아닌 진행 중으로 알린다.
            logFailure("소셜 연결 해제 상태 조회 실패", exception)
            RevocationStatus.PENDING
        }
    }

    fun process(
        taskId: String,
    ) {
        val claim = try {
            socialUnlinkService.claim(taskId)
        } catch (exception: RuntimeException) {
            // 임대를 기록하지 못했으면 외부 호출을 하지 않는다. 작업은 그대로 남아 다음 주기에 다시 시도된다.
            logFailure("소셜 연결 해제 작업 임대 실패", exception)
            null
        }

        // 다른 작업자가 처리 중이거나 이미 끝난 작업이다.
        if (claim == null) {
            return
        }

        try {
            unlink(claim)
            socialUnlinkService.complete(claim)
        } catch (exception: RuntimeException) {
            // 탈퇴는 유지하고 해제만 나중에 다시 시도한다. 토큰과 제공자 응답 원문은 남기지 않고 예외 타입만 기록한다.
            logFailure("소셜 연결 해제 실패, 재시도 대기", exception)
            scheduleRetry(claim, exception)
        }
    }

    private fun unlink(
        claim: UnlinkClaim,
    ) {
        when (claim.provider) {
            SocialProvider.APPLE -> {
                val appleCredential = requireNotNull(claim.appleCredential) { "Apple 연결 해제에는 재발급 토큰이 필요합니다." }
                appleOAuthClient.revoke(claim.socialId, appleCredential)
            }

            SocialProvider.KAKAO -> kakaoOAuthClient.unlink(claim.socialId)

            SocialProvider.GOOGLE -> error("Google은 연결 해제 작업을 만들지 않습니다.")
        }
    }

    private fun scheduleRetry(
        claim: UnlinkClaim,
        failure: RuntimeException,
    ) {
        // 클라이언트가 감싼 예외보다 실제 원인의 타입이 장애를 구분하는 데 쓸모 있다.
        val failureType = (failure.cause ?: failure).javaClass.name
        try {
            socialUnlinkService.retryLater(claim, failureType)
        } catch (exception: RuntimeException) {
            // 실패를 기록하지 못해도 임대가 만료되면 다른 실행이 작업을 다시 가져간다.
            logFailure("소셜 연결 해제 재시도 기록 실패", exception)
        }
    }

    // 예외 메시지에는 토큰이나 제공자 응답이 섞일 수 있어 남기지 않고, 장애를 구분할 수 있는 원인 예외의 타입만 기록한다.
    private fun logFailure(
        message: String,
        exception: RuntimeException,
    ) {
        val failureType = (exception.cause ?: exception).javaClass.name
        log.warn("{} type={}", message, failureType)
    }
}
