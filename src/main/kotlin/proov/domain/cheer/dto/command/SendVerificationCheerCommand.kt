package proov.domain.cheer.dto.command

import proov.domain.cheer.enums.CheerType

class SendVerificationCheerCommand private constructor(
    val verificationId: String,
    val cheerType: CheerType,
) {
    companion object {
        fun of(
            verificationId: String,
            cheerType: CheerType,
        ): SendVerificationCheerCommand {
            return SendVerificationCheerCommand(verificationId, cheerType)
        }
    }
}
