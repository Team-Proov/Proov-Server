package proov.global.common.extension

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import proov.domain.user.enums.SocialProvider
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class EnumExtensionsTests {
    @Test
    fun acceptsNamesRegardlessOfCase() {
        assertThat(ofIgnoreCase<SocialProvider>("KAKAO")).isEqualTo(SocialProvider.KAKAO)
        assertThat(ofIgnoreCase<SocialProvider>("kakao")).isEqualTo(SocialProvider.KAKAO)
        assertThat(ofIgnoreCase<SocialProvider>("GoOgLe")).isEqualTo(SocialProvider.GOOGLE)
    }

    @Test
    fun supportsEnumsOtherThanSocialProviders() {
        assertThat(ofIgnoreCase<SampleStatus>("open")).isEqualTo(SampleStatus.OPEN)
        assertThat(ofIgnoreCaseOrNull<SampleStatus>("cLoSeD")).isEqualTo(SampleStatus.CLOSED)
    }

    @Test
    fun optionalLookupReturnsNullForUnknownOrMissingValues() {
        assertThat(ofIgnoreCaseOrNull<SocialProvider>("NAVER")).isNull()
        assertThat(ofIgnoreCaseOrNull<SocialProvider>(null)).isNull()
        assertThat(ofIgnoreCaseOrNull<SampleStatus>("")).isNull()
    }

    @Test
    fun doesNotSilentlyTrimInvalidInput() {
        assertThat(ofIgnoreCaseOrNull<SocialProvider>(" KAKAO ")).isNull()
    }

    @Test
    fun requiredLookupUsesTheCommonInputError() {
        for (value in listOf(null, "", "NAVER")) {
            assertThatThrownBy { ofIgnoreCase<SocialProvider>(value) }
                .isInstanceOfSatisfying(CustomException::class.java) { exception ->
                    assertThat(exception.errorCode).isEqualTo(ErrorCode.INVALID_INPUT)
                }
        }
    }

    private enum class SampleStatus {
        OPEN,
        CLOSED,
    }
}
