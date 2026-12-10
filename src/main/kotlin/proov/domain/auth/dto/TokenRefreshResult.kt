package proov.domain.auth.dto

import proov.domain.auth.dto.response.TokenResponse

/**
 * Refresh Token 재발급 시도 한 건의 처리 결과를 표현하는 서비스 내부 타입이다.
 * 발급에 성공하면 새 Access Token과 Refresh Token을 담고, 거절하면 무효 토큰, 중복 요청, 재사용을 구분한다.
 */
sealed interface TokenRefreshResult {
    // 교체에 성공해 앱에 전달할 새 Access Token과 Refresh Token을 담는다.
    data class Issued(
        val tokens: TokenResponse,
    ) : TokenRefreshResult

    // 등록되지 않았거나 폐기 또는 만료된 토큰, 혹은 세션 수명이 1분 미만인 미사용 토큰이다.
    data object InvalidToken : TokenRefreshResult

    // 유예 시간 안의 중복 요청이다. 추가 토큰을 발급하거나 세션을 폐기하지 않는다.
    data object DuplicateRequest : TokenRefreshResult

    // 이미 사용한 토큰이 유예 시간 이후 다시 제출돼 같은 세션을 폐기했다. 폐기가 커밋된 뒤 AuthFacade가 재사용 오류를 반환한다.
    data object ReuseDetected : TokenRefreshResult
}
