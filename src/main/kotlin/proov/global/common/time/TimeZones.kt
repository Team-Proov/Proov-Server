package proov.global.common.time

import java.time.ZoneId

object TimeZones {
    // 아직 시간대를 설정하지 않은 회원에게 공약과 인증이 같은 달력 날짜를 적용한다.
    val DEFAULT_USER_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
}
