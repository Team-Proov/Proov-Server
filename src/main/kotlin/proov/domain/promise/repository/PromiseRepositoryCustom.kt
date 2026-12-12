package proov.domain.promise.repository

interface PromiseRepositoryCustom {
    fun lockDestinationMembership(
        userId: String,
        sourceMembershipId: String,
        destinationGroupId: String,
    ): String?
}
