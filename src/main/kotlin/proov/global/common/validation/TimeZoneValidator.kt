package proov.global.common.validation

import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import java.time.ZoneId

// 앱이 보낸 기기 시간대가 서버가 아는 IANA 시간대 이름인지 검사한다.
class TimeZoneValidator : ConstraintValidator<ValidTimeZone, String> {
    // JVM이 지원하는 시간대 전체 목록을 요청마다 복사하지 않고 검증기에서 재사용한다.
    private val availableTimeZoneIds = ZoneId.getAvailableZoneIds()

    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        // null은 시간대를 보내지 않은 요청이므로 통과시킨다.
        // +09:00 같은 오프셋 표기는 일광 절약 시간을 따라가지 못해 날짜가 어긋나므로 받지 않고, tzdb에 있는 이름만 받는다.
        // 기기가 보낼 수 있는 UTC, Etc/GMT-9 같은 이름도 tzdb에 있으므로 허용한다.
        return value == null || value in availableTimeZoneIds
    }
}
