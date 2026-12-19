package proov.domain.cheer.dto.request

import proov.domain.cheer.dto.command.SendPromiseCheerCommand
import proov.domain.cheer.dto.command.SendVerificationCheerCommand
import proov.domain.cheer.enums.CheerType

data class SendCheerRequest(
    val cheerType: CheerType,
) {
    fun toPromiseCheerCommand(
        promiseId: String,
    ): SendPromiseCheerCommand {
        return SendPromiseCheerCommand.of(promiseId, cheerType)
    }

    fun toVerificationCheerCommand(
        verificationId: String,
    ): SendVerificationCheerCommand {
        return SendVerificationCheerCommand.of(verificationId, cheerType)
    }
}
