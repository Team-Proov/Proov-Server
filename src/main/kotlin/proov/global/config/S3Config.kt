package proov.global.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import java.time.Duration

@Configuration
class S3Config {
    @Bean
    fun s3Client(
        @Value("\${proov.s3.region:ap-northeast-2}") region: String,
    ): S3Client {
        return S3Client.builder()
            .region(Region.of(region))
            .overrideConfiguration {
                it.apiCallAttemptTimeout(Duration.ofSeconds(15)).apiCallTimeout(Duration.ofSeconds(35))
            }
            .build()
    }
}
