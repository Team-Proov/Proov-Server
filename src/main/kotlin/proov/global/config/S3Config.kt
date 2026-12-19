package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.time.Duration

// 사진을 저장하는 S3 클라이언트와 업로드 주소 서명기를 만든다.
// 자격증명은 SDK 기본 체인(환경변수, Lambda 실행 역할 등)에서 요청할 때 읽는다. 자격증명이 없어도 서버는 기동한다.
@Configuration
@EnableConfigurationProperties(S3Properties::class)
class S3Config {
    @Bean
    fun s3Client(
        properties: S3Properties,
    ): S3Client {
        // S3 지연이 업로드 요청 스레드를 오래 점유하지 않게 한 번의 시도와 재시도를 포함한 전체 시간을 제한한다.
        val timeouts = ClientOverrideConfiguration.builder()
            .apiCallAttemptTimeout(ATTEMPT_TIMEOUT)
            .apiCallTimeout(TOTAL_TIMEOUT)
            .build()

        return S3Client.builder().region(Region.of(properties.region)).overrideConfiguration(timeouts).build()
    }

    // 서명은 서버 안에서 계산하며 S3로 요청을 보내지 않는다.
    @Bean
    fun s3Presigner(
        properties: S3Properties,
    ): S3Presigner {
        return S3Presigner.builder().region(Region.of(properties.region)).build()
    }

    companion object {
        // 10MB 사진 한 장을 보내는 한 번의 시도에 허용하는 시간이다.
        private val ATTEMPT_TIMEOUT = Duration.ofSeconds(10)

        // SDK의 재시도를 포함한 전체 제한이다. Lambda와 API Gateway의 응답 제한(28초)보다 짧게 둔다.
        private val TOTAL_TIMEOUT = Duration.ofSeconds(25)
    }
}
