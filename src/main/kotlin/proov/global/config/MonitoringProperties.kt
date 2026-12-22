package proov.global.config

import org.springframework.boot.context.properties.ConfigurationProperties

// Prometheus가 지표 경로를 긁어 갈 때 제시하는 수집 전용 계정이다. 앱 사용자의 로그인 정보와는 관계가 없다.
@ConfigurationProperties(prefix = "proov.monitoring")
class MonitoringProperties(
    val metricsUsername: String,
    // 비워 두면 지표 경로는 어떤 계정으로도 열리지 않는다. 지표를 수집하는 환경에서만 충분히 긴 난수를 주입한다.
    val metricsPassword: String,
)
