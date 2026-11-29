package proov.domain.user.enums

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class SocialProviderTests {
    @Test
    fun acceptsProviderRegardlessOfCase() {
        assertThat(SocialProvider.ofIgnoreCase("KAKAO")).isEqualTo(SocialProvider.KAKAO)
        assertThat(SocialProvider.ofIgnoreCase("kakao")).isEqualTo(SocialProvider.KAKAO)
        assertThat(SocialProvider.ofIgnoreCase("GoOgLe")).isEqualTo(SocialProvider.GOOGLE)
    }

    @Test
    fun optionalLookupReturnsNullForUnknownOrMissingProvider() {
        assertThat(SocialProvider.ofIgnoreCaseOrNull("NAVER")).isNull()
        assertThat(SocialProvider.ofIgnoreCaseOrNull(null)).isNull()
    }

    @Test
    fun requiredLookupUsesTheCommonInputError() {
        assertThatThrownBy { SocialProvider.ofIgnoreCase(null) }
            .isInstanceOfSatisfying(CustomException::class.java) { exception ->
                assertThat(exception.errorCode).isEqualTo(ErrorCode.INVALID_INPUT)
            }
    }
}
