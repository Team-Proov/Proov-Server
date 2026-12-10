package proov.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.presigner.S3Presigner

@TestConfiguration(proxyBeanMethods = false)
class PhotoSigningTestConfig {
    @Bean
    @Primary
    fun localPhotoSigner(): S3Presigner {
        return S3Presigner.builder()
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .region(Region.AP_NORTHEAST_2)
            .build()
    }
}
