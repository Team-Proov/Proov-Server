package proov.domain.promise.enums

enum class VerificationMethod { TEXT, PHOTO }

// 앱이 선택한 인증 방식을 DB 열 하나에 저장한다. 기존 공약은 텍스트 인증으로 읽는다.
enum class VerificationMode(val methods: Set<VerificationMethod>) {
    TEXT(setOf(VerificationMethod.TEXT)),
    PHOTO(setOf(VerificationMethod.PHOTO)),
    TEXT_AND_PHOTO(setOf(VerificationMethod.TEXT, VerificationMethod.PHOTO)),
    ;

    companion object {
        fun from(
            methods: Set<VerificationMethod>,
        ): VerificationMode {
            return entries.firstOrNull { it.methods == methods }
                ?: throw IllegalArgumentException("공약 인증 방식을 하나 이상 선택해야 합니다.")
        }
    }
}
