package proov.domain.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.user.dto.response.MyPageResponse
import proov.domain.user.repository.MyPageRepository
import java.time.Clock
import java.time.ZoneId

@Service
class MyPageService(
    private val userService: UserService,
    private val myPageRepository: MyPageRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun getMyPage(
        userId: String,
    ): MyPageResponse {
        val member = userService.getById(userId)
        val zone = member.timeZone ?: DEFAULT_TIME_ZONE
        val now = clock.instant()
        val streak = myPageRepository.findVerificationStreak(member.id, zone, now)

        return MyPageResponse(member.id, member.nickname, streak.current, streak.longest)
    }

    companion object {
        private val DEFAULT_TIME_ZONE = ZoneId.of("Asia/Seoul")
    }
}
