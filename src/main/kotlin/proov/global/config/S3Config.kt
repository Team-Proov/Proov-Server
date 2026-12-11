package proov.global.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.time.Duration

@Configuration
@EnableScheduling
class S3Config {
    @Bean
    fun s3Presigner(
        @Value("\${proov.s3.region:ap-northeast-2}") region: String,
    ): S3Presigner {
        return S3Presigner.builder().region(Region.of(region)).build()
    }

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
