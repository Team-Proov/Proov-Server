package proov.domain

import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.PersistenceException
import jakarta.persistence.RollbackException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.jdbc.datasource.init.ScriptUtils
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import proov.TestcontainersConfiguration
import proov.domain.auth.token.OpaqueTokens
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.pledge.entity.Pledge
import proov.domain.room.entity.Room
import proov.domain.room.entity.RoomMember
import proov.domain.room.enums.RoomMemberRole
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.model.Nickname
import proov.domain.verification.entity.Verification
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

@SpringBootTest(properties = [
    "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
    "spring.jpa.properties.jakarta.persistence.schema-generation.database.action=drop-and-create",
    "spring.jpa.properties.jakarta.persistence.schema-generation.scripts.action=create",
    "spring.jpa.properties.jakarta.persistence.schema-generation.scripts.create-target=build/generated-schema.sql",
    "spring.jpa.properties.hibernate.hbm2ddl.schema-generation.script.append=false",
])
@Import(TestcontainersConfiguration::class)
@Transactional
class EntitySchemaIntegrationTests(
    @Autowired private val entityManager: EntityManager,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManagerFactory: EntityManagerFactory,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val dataSource: DataSource,
) {
    @Test
    fun allEntitiesRoundTripThroughPostgresql() {
        val fixture = fixture()
        fixture.room.end(ENDS_AT)
        fixture.owner.completeOnboarding()
        entityManager.flush()
        entityManager.clear()

        val room = entityManager.find(Room::class.java, fixture.room.id)
        assertThat(room.name).isEqualTo("함께 실천")
        assertThat(room.inviteCode).isEqualTo("PROOV123")
        assertThat(room.capacity).isEqualTo(10)
        assertThat(room.endedAt).isEqualTo(ENDS_AT)

        val member = entityManager.find(RoomMember::class.java, fixture.member.id)
        assertThat(member.roomId).isEqualTo(room.id)
        assertThat(member.userId).isEqualTo(fixture.owner.id)
        assertThat(member.role).isEqualTo(RoomMemberRole.OWNER)
        assertThat(member.createdAt).isNotNull()

        val pledge = entityManager.find(Pledge::class.java, fixture.pledge.id)
        assertThat(pledge.roomMemberId).isEqualTo(member.id)
        assertThat(pledge.title).isEqualTo("매일 책 읽기")
        assertThat(pledge.weeklyTargetDays).isEqualTo(7)
        assertThat(pledge.dailyTargetCount).isEqualTo(2)
        assertThat(pledge.startsAt).isEqualTo(STARTS_AT)
        assertThat(pledge.endsAt).isEqualTo(ENDS_AT)
        assertThat(pledge.revisionCount).isZero()

        val verification = entityManager.find(Verification::class.java, fixture.verification.id)
        assertThat(verification.pledgeId).isEqualTo(pledge.id)
        assertThat(verification.content).isEqualTo(CONTENT)
        assertThat(verification.verifiedAt).isEqualTo(VERIFIED_AT)

        val pledgeCheer = entityManager.find(Cheer::class.java, fixture.pledgeCheer.id)
        assertThat(pledgeCheer.senderUserId).isEqualTo(fixture.friend.id)
        assertThat(pledgeCheer.pledgeId).isEqualTo(pledge.id)
        assertThat(pledgeCheer.verificationId).isNull()
        assertThat(pledgeCheer.type).isEqualTo(CheerType.GREAT_JOB)
        val verificationCheer = entityManager.find(Cheer::class.java, fixture.verificationCheer.id)
        assertThat(verificationCheer.verificationId).isEqualTo(verification.id)
        assertThat(verificationCheer.pledgeId).isEqualTo(pledge.id)
        assertThat(verificationCheer.type).isEqualTo(CheerType.CONGRATULATIONS)
        assertThat(entityManager.find(User::class.java, fixture.owner.id).onboardingCompleted).isTrue()

        for ((table, id) in listOf(
            "rooms" to room.id,
            "room_members" to member.id,
            "pledges" to pledge.id,
            "verifications" to verification.id,
            "cheers" to pledgeCheer.id,
        )) {
            assertThat(id).hasSize(13)
            assertThat(jdbcTemplate.queryForObject("select col_description(?::regclass, attnum) from pg_attribute where attrelid = ?::regclass and attname = 'id'", String::class.java, table, table))
                .endsWith("IDX")
        }
    }

    @Test
    fun scalarReferenceColumnsHaveIndexesWithoutForeignKeys() {
        assertThat(jdbcTemplate.queryForObject("select count(*) from information_schema.table_constraints where constraint_schema = 'public' and constraint_type = 'FOREIGN KEY'", Int::class.java)).isZero()
        val references = listOf(
            "room_members" to "room_id",
            "room_members" to "user_id",
            "pledges" to "room_member_id",
            "verifications" to "pledge_id",
            "cheers" to "sender_user_id",
            "cheers" to "pledge_id",
            "cheers" to "verification_id",
        )
        for ((table, column) in references) {
            val count = jdbcTemplate.queryForObject(
                "select count(*) from pg_index i join pg_class t on t.oid = i.indrelid join pg_namespace n on n.oid = t.relnamespace join pg_attribute a on a.attrelid = t.oid and a.attnum = i.indkey[0] where n.nspname = 'public' and t.relname = ? and a.attname = ? and i.indisvalid",
                Int::class.java,
                table,
                column,
            )
            assertThat(count).describedAs("$table.$column 선두 인덱스").isGreaterThan(0)
        }
        val indexes = jdbcTemplate.queryForList("select indexdef from pg_indexes where schemaname = 'public' and tablename = 'room_members'", String::class.java).filterNotNull()
        assertThat(indexes).anyMatch { it.contains("UNIQUE") && it.contains("(room_id, user_id)") && it.contains("WHERE") }
        assertThat(indexes).anyMatch { it.contains("UNIQUE") && it.contains("(room_id)") && it.contains("OWNER") }
    }

    @Test
    fun duplicateActiveMembershipIsRejected() {
        val fixture = fixture()
        assertThatThrownBy {
            persist(RoomMember.create(fixture.room.id, fixture.owner.id))
            entityManager.flush()
        }.isInstanceOf(PersistenceException::class.java)
    }

    @Test
    fun roomHasOnlyOneActiveOwner() {
        val fixture = fixture()
        assertThatThrownBy {
            persist(RoomMember.create(fixture.room.id, fixture.friend.id, RoomMemberRole.OWNER))
            entityManager.flush()
        }.isInstanceOf(PersistenceException::class.java)
    }

    @Test
    fun leavingAndRejoiningCreatesANewMembership() {
        val fixture = fixture()
        entityManager.remove(fixture.member)
        entityManager.flush()
        val rejoinedRoomMember = persist(RoomMember.create(fixture.room.id, fixture.owner.id, RoomMemberRole.OWNER))
        entityManager.flush()
        entityManager.clear()

        assertThat(rejoinedRoomMember.id).isNotEqualTo(fixture.member.id)
        assertThat(entityManager.find(RoomMember::class.java, fixture.member.id)).isNull()
        assertThat(entityManager.find(RoomMember::class.java, rejoinedRoomMember.id)).isNotNull()
        assertThat(jdbcTemplate.queryForObject("select count(*) from room_members where room_id = ?", Int::class.java, fixture.room.id)).isEqualTo(2)
    }

    @Test
    fun timestampsAreStoredWithTimeZoneAndConnectionsUseUtc() {
        val fixture = fixture()
        assertThat(jdbcTemplate.queryForObject("show timezone", String::class.java)).isEqualTo("UTC")
        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from information_schema.columns where table_schema = 'public' and table_name in ('rooms','room_members','pledges','verifications','cheers') and data_type = 'timestamp without time zone'",
            Int::class.java,
        )).isZero()
        assertThat(jdbcTemplate.queryForObject("select verified_at::text from verifications where id = ?", String::class.java, fixture.verification.id))
            .isEqualTo("2026-12-02 10:20:30.123456+00")
        val referenceColumns = jdbcTemplate.queryForList(
            "select character_maximum_length from information_schema.columns where table_schema = 'public' and table_name in ('rooms','room_members','pledges','verifications','cheers') and (column_name = 'id' or column_name like '%_id')",
            Int::class.java,
        )
        assertThat(referenceColumns).isNotEmpty().allMatch { it == 13 }
    }

    @Test
    fun databaseRejectsInvalidCapacityEvenWhenBypassingTheFactory() {
        val fixture = fixture()
        assertThatThrownBy {
            jdbcTemplate.update("update rooms set capacity = 11 where id = ?", fixture.room.id)
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun databaseRejectsInvalidVerificationContent() {
        val fixture = fixture()
        assertThatThrownBy {
            jdbcTemplate.update("update verifications set content = '짧은 인증' where id = ?", fixture.verification.id)
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun softDeletionHidesEveryDomainEntity() {
        val fixture = fixture()
        val entities = listOf(
            fixture.pledgeCheer, fixture.verificationCheer, fixture.verification,
            fixture.pledge, fixture.member, fixture.room,
        )
        entities.forEach(entityManager::remove)
        entityManager.flush()
        entityManager.clear()
        assertThat(entityManager.find(Room::class.java, fixture.room.id)).isNull()
        assertThat(entityManager.find(RoomMember::class.java, fixture.member.id)).isNull()
        assertThat(entityManager.find(Pledge::class.java, fixture.pledge.id)).isNull()
        assertThat(entityManager.find(Verification::class.java, fixture.verification.id)).isNull()
        assertThat(entityManager.find(Cheer::class.java, fixture.pledgeCheer.id)).isNull()
        assertThat(jdbcTemplate.queryForObject("select version from pledges where id = ?", Long::class.java, fixture.pledge.id)).isEqualTo(1L)
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun concurrentPledgeRevisionsDoNotLoseTheRevisionCount() {
        val transactionTemplate = TransactionTemplate(transactionManager)
        val fixture = requireNotNull(transactionTemplate.execute { fixture() })
        val firstEntityManager = entityManagerFactory.createEntityManager()
        val secondEntityManager = entityManagerFactory.createEntityManager()
        try {
            firstEntityManager.transaction.begin()
            secondEntityManager.transaction.begin()
            val firstPledge = firstEntityManager.find(Pledge::class.java, fixture.pledge.id)
            val secondPledge = secondEntityManager.find(Pledge::class.java, fixture.pledge.id)
            firstPledge.revise(fixture.member.id, "첫 번째 수정", 7, 1, STARTS_AT, ENDS_AT)
            firstEntityManager.transaction.commit()
            secondPledge.revise(fixture.member.id, "두 번째 수정", 7, 1, STARTS_AT, ENDS_AT)
            assertThatThrownBy { secondEntityManager.transaction.commit() }.isInstanceOf(RollbackException::class.java)
            assertThat(jdbcTemplate.queryForObject("select revision_count from pledges where id = ?", Int::class.java, fixture.pledge.id)).isEqualTo(1)
        } finally {
            if (firstEntityManager.transaction.isActive) firstEntityManager.transaction.rollback()
            if (secondEntityManager.transaction.isActive) secondEntityManager.transaction.rollback()
            firstEntityManager.close()
            secondEntityManager.close()
            transactionTemplate.executeWithoutResult {
                jdbcTemplate.update("delete from cheers where pledge_id = ?", fixture.pledge.id)
                jdbcTemplate.update("delete from verifications where pledge_id = ?", fixture.pledge.id)
                jdbcTemplate.update("delete from pledges where id = ?", fixture.pledge.id)
                jdbcTemplate.update("delete from room_members where room_id = ?", fixture.room.id)
                jdbcTemplate.update("delete from rooms where id = ?", fixture.room.id)
                jdbcTemplate.update("delete from users where id in (?, ?)", fixture.owner.id, fixture.friend.id)
            }
        }
    }

    @Test
    fun membershipResolvesBothDirectionsOfTheManyToManyRelationship() {
        val fixture = fixture()
        val otherRoom = persist(Room.create("두 번째 모임", "SECONDROOM", 10))
        persist(RoomMember.create(otherRoom.id, fixture.friend.id, RoomMemberRole.OWNER))
        persist(RoomMember.create(otherRoom.id, fixture.owner.id))
        persist(RoomMember.create(fixture.room.id, fixture.friend.id))
        entityManager.flush()
        assertThat(jdbcTemplate.queryForObject("select count(*) from room_members where user_id = ? and deleted_at is null", Int::class.java, fixture.owner.id)).isEqualTo(2)
        assertThat(jdbcTemplate.queryForObject("select count(*) from room_members where room_id = ? and deleted_at is null", Int::class.java, fixture.room.id)).isEqualTo(2)
    }

    @Test
    fun allCheerTypesRoundTripAsStrings() {
        val fixture = fixture()
        for (type in CheerType.entries) {
            val cheer = persist(Cheer.forPledge(fixture.friend.id, fixture.pledge.id, type))
            entityManager.flush()
            entityManager.detach(cheer)
            assertThat(entityManager.find(Cheer::class.java, cheer.id).type).isEqualTo(type)
        }
    }

    @Test
    fun latestVerificationQueryUsesItsOrderedIndex() {
        val fixture = fixture()
        jdbcTemplate.update(
            "insert into verifications (id, pledge_id, content, verified_at, created_at, updated_at) select lpad(upper(to_hex(n)), 13, '0'), ?, ?, timestamptz '2026-12-02 00:00:00+00' + n * interval '1 second', now(), now() from generate_series(1, 10000) as n",
            fixture.pledge.id,
            CONTENT,
        )
        jdbcTemplate.execute("analyze verifications")
        val plan = jdbcTemplate.queryForList(
            "explain (costs off) select id, verified_at from verifications where pledge_id = ? and deleted_at is null order by verified_at desc, id desc limit 20",
            String::class.java,
            fixture.pledge.id,
        ).filterNotNull().joinToString("\n")
        assertThat(plan).contains("Index Scan").doesNotContain("Seq Scan")
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun generatedDeploymentSqlPreservesExistingUsersAndMatchesEntitySchema() {
        val schema = "migration_check_" + UUID.randomUUID().toString().replace("-", "").take(12)
        dataSource.connection.use { connection ->
            val migrationJdbc = JdbcTemplate(SingleConnectionDataSource(connection, true))
            try {
                migrationJdbc.execute("create schema $schema")
                migrationJdbc.execute("set search_path to $schema")
                migrationJdbc.execute("create table users (id varchar(13) primary key, social_provider varchar(10) not null, social_id varchar(255) not null, created_at timestamptz not null, updated_at timestamptz not null, constraint uk_users_social_account unique (social_provider, social_id))")
                migrationJdbc.update("insert into users values ('0ABCDEFGHJKMN', 'KAKAO', 'existing-account', now(), now())")
                for (file in listOf("20261129_account_lifecycle.sql", "20261130_social_auth_hardening.sql", "20261201_domain_entities.sql")) {
                    ScriptUtils.executeSqlScript(connection, ClassPathResource("db/manual/$file"))
                }
                ScriptUtils.executeSqlScript(connection, ClassPathResource("db/manual/20261201_domain_entities.sql"))
                assertThat(migrationJdbc.queryForObject("select social_id from users", String::class.java)).isEqualTo("existing-account")
                assertThat(migrationJdbc.queryForObject("select onboarding_completed from users", Boolean::class.java)).isFalse()
                val tableFilter = "('rooms','room_members','pledges','verifications','cheers')"
                val columns = "select table_name, column_name, data_type, character_maximum_length, is_nullable, column_default from information_schema.columns where table_schema = ? and table_name in $tableFilter order by table_name, ordinal_position"
                assertThat(migrationJdbc.queryForList(columns, schema)).isEqualTo(migrationJdbc.queryForList(columns, "public"))
                val indexes = "select indexdef from pg_indexes where schemaname = ? and tablename in $tableFilter order by tablename, indexname"
                fun normalizedIndexes(
                    namespace: String,
                ): List<String> {
                    return migrationJdbc.queryForList(indexes, String::class.java, namespace).filterNotNull()
                        .map { it.replace("ON $namespace.", "ON schema.") }
                }
                assertThat(normalizedIndexes(schema)).isEqualTo(normalizedIndexes("public"))
                assertThat(migrationJdbc.queryForObject("select count(*) from information_schema.table_constraints where constraint_schema = ? and constraint_type = 'FOREIGN KEY'", Int::class.java, schema)).isZero()
            } finally {
                // 기존 SQL의 BEGIN 도중 실패하더라도 검증 스키마와 연결 설정을 남기지 않는다.
                migrationJdbc.execute("rollback")
                migrationJdbc.execute("set search_path to public")
                migrationJdbc.execute("drop schema if exists $schema cascade")
            }
        }
    }

    private fun fixture(): Fixture {
        val owner = persist(User.create(SocialProvider.GOOGLE, "entity-owner", Nickname.of("엔티티 회원"), OpaqueTokens.hash("entity-owner")))
        val friend = persist(User.create(SocialProvider.GOOGLE, "entity-friend", Nickname.of("엔티티 친구"), OpaqueTokens.hash("entity-friend")))
        val room = persist(Room.create(" 함께 실천 ", " proov123 ", 10))
        val member = persist(RoomMember.create(room.id, owner.id, RoomMemberRole.OWNER))
        val pledge = persist(Pledge.create(member.id, "매일 책 읽기", 7, 2, STARTS_AT, ENDS_AT))
        val verification = persist(Verification.create(pledge.id, CONTENT, VERIFIED_AT))
        val pledgeCheer = persist(Cheer.forPledge(friend.id, pledge.id, CheerType.GREAT_JOB))
        val verificationCheer = persist(Cheer.forVerification(friend.id, verification, CheerType.CONGRATULATIONS))
        entityManager.flush()
        return Fixture(owner, friend, room, member, pledge, verification, pledgeCheer, verificationCheer)
    }

    private fun <T : Any> persist(
        entity: T,
    ): T {
        entityManager.persist(entity)
        return entity
    }

    private data class Fixture(
        val owner: User,
        val friend: User,
        val room: Room,
        val member: RoomMember,
        val pledge: Pledge,
        val verification: Verification,
        val pledgeCheer: Cheer,
        val verificationCheer: Cheer,
    )

    companion object {
        private val STARTS_AT = Instant.parse("2026-12-01T15:00:00Z")
        private val ENDS_AT = Instant.parse("2026-12-29T15:00:00Z")
        private val VERIFIED_AT = Instant.parse("2026-12-02T10:20:30.123456Z")
        private const val CONTENT = "오늘도 책을 읽고 약속한 목표를 끝까지 실천했습니다."
    }
}
