package proov.domain.cheer.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.cheer.entity.Cheer

interface CheerRepository : JpaRepository<Cheer, String>, CheerRepositoryCustom
