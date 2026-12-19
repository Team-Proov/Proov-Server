package proov.domain.cheer.repository

import proov.domain.cheer.dto.projection.ReceivedCheerSummaryProjection

interface CheerRepositoryCustom {
    fun findPromiseReceivedCheers(
        viewerUserId: String,
        promiseId: String,
    ): List<ReceivedCheerSummaryProjection>
}
