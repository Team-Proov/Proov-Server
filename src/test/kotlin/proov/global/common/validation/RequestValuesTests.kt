package proov.global.common.validation

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class RequestValuesTests {
    @Test
    fun preservesTokenTextWithoutModifyingIt() {
        assertThat("header.payload.signature".requireText()).isEqualTo("header.payload.signature")
    }

    @Test
    fun rejectsMissingAndBlankTextWithTheCommonInputError() {
        for (value in listOf(null, "", " \n\t")) {
            assertThatThrownBy { value.requireText() }
                .isInstanceOfSatisfying(CustomException::class.java) { exception ->
                    assertThat(exception.errorCode).isEqualTo(ErrorCode.INVALID_INPUT)
                }
        }
    }
}
