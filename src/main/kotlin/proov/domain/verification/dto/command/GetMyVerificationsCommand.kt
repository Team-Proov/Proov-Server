package proov.domain.verification.dto.command

import proov.global.common.pagination.TimeCursor

class GetMyVerificationsCommand(
    val cursor: TimeCursor?,
    val size: Int,
    val recordSize: Int,
)
