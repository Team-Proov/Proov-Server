package proov.domain.user.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.user.entity.UserWithdrawal

interface UserWithdrawalRepository : JpaRepository<UserWithdrawal, String>
