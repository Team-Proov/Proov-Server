package proov.domain.auth.dto

import proov.domain.auth.dto.response.TokenResponse

/** 재사용 시 세션 폐기를 커밋한 다음 오류를 반환하기 위해 결과로 전달한다. */
sealed interface RefreshResult {
    data class Issued(val tokens: TokenResponse) : RefreshResult
    data object Invalid : RefreshResult
    data object Race : RefreshResult
    data object Reused : RefreshResult
}
