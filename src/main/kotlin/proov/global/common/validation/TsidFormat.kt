package proov.global.common.validation

// 64비트 TSID의 Crockford Base32 표기다. 첫 글자는 3비트만 사용하므로 0부터 7까지다.
object TsidFormat {
    const val PATTERN = "[0-7][0-9A-HJKMNP-TV-Z]{12}"
}
