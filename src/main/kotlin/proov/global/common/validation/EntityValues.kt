package proov.global.common.validation

import io.hypersistence.tsid.TSID
import java.text.Normalizer

private val grapheme = Regex("\\X")
private val invisibleCharacters = setOf(0x115F, 0x1160, 0x2800, 0x3164, 0xFFA0)
private val nonVisibleTypes = setOf(
    Character.CONTROL.toInt(),
    Character.FORMAT.toInt(),
    Character.NON_SPACING_MARK.toInt(),
    Character.COMBINING_SPACING_MARK.toInt(),
    Character.ENCLOSING_MARK.toInt(),
    Character.SPACE_SEPARATOR.toInt(),
    Character.LINE_SEPARATOR.toInt(),
    Character.PARAGRAPH_SEPARATOR.toInt(),
    Character.PRIVATE_USE.toInt(),
    Character.SURROGATE.toInt(),
    Character.UNASSIGNED.toInt(),
)
private val invalidTypes = setOf(Character.PRIVATE_USE.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt())

internal fun canonicalTsid(
    value: String,
): String {
    require(TSID.isValid(value)) { "유효한 TSID가 필요합니다." }
    return TSID.from(value).toString()
}

internal fun normalizedTitle(
    value: String,
): String {
    val normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
    require(normalized.isNotBlank() && normalized.length <= 120 && grapheme.findAll(normalized).count() in 1..15) {
        "이름은 1자 이상 15자까지 입력할 수 있습니다."
    }
    val codePoints = normalized.codePoints().toArray()
    // 이모지 조합 문자는 보존하되 숨김 문자와 잘못된 유니코드로 이름을 가리지 못하게 한다.
    require(codePoints.none {
        Character.isISOControl(it) || it in invisibleCharacters || Character.getType(it) in invalidTypes ||
            (Character.getType(it) == Character.FORMAT.toInt() && it != 0x200C && it != 0x200D)
    }) { "이름에 제어 문자나 숨김 문자를 사용할 수 없습니다." }
    require(codePoints.any { Character.getType(it) !in nonVisibleTypes }) { "화면에 보이는 이름이 필요합니다." }
    return normalized
}
