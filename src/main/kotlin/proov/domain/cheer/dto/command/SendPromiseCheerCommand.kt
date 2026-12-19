package proov.domain.cheer.dto.command

import proov.domain.cheer.enums.CheerType

class SendPromiseCheerCommand private constructor(
    val promiseId: String,
    val cheerType: CheerType,
) {
    companion object {
        fun of(
            promiseId: String,
            cheerType: CheerType,
        ): SendPromiseCheerCommand {
            return SendPromiseCheerCommand(promiseId, cheerType)
        }
    }
}
