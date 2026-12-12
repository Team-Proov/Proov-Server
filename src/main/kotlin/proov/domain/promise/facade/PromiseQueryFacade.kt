package proov.domain.promise.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.service.PromiseQueryService
import proov.domain.user.service.UserService

@Component
class PromiseQueryFacade(
    private val userService: UserService,
    private val promiseQueryService: PromiseQueryService,
) {
    // 회원 확인과 공약 조회를 연결한다. 읽기 요청에는 모임이나 공약 행의 쓰기 잠금을 사용하지 않는다.
    @Transactional(readOnly = true)
    fun getPromiseDetail(
        userId: String,
        promiseId: String,
    ): PromiseDetailResponse {
        userService.getById(userId)

        return promiseQueryService.getDetail(userId, promiseId)
    }
}
