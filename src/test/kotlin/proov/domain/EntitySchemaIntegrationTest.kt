package proov.domain

import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.PersistenceException
import jakarta.persistence.RollbackException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import proov.TestcontainersConfiguration
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@ApplyExtension(SpringExtension::class)
@SpringBootTest(properties = ["spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true"])
@Import(TestcontainersConfiguration::class)
class EntitySchemaIntegrationTest(
    @Autowired private val entityManager: EntityManager,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManagerFactory: EntityManagerFactory,
    @Autowired private val transactionManager: PlatformTransactionManager,
) : FunSpec() {
    init {
        test("엔티티를 PostgreSQL에 저장하고 다시 조회한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    allEntitiesRoundTripThroughPostgresql()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("회원 현지 자정을 경계로 인증을 나누고 같은 날의 여러 인증을 함께 집계한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    val fixture = fixture()
                    val zone = ZoneId.of("Asia/Seoul")
                    fixture.owner.updateTimeZone(zone)
                    persist(
                        Verification.create(
                            fixture.promise.id,
                            CONTENT,
                            Instant.parse("2026-12-02T14:59:59Z"),
                        ),
                    )
                    persist(
                        Verification.create(
                            fixture.promise.id,
                            CONTENT,
                            Instant.parse("2026-12-02T15:00:00Z"),
                        ),
                    )
                    entityManager.flush()

                    val countsByDay = jdbcTemplate.queryForList(
                        """select count(*) from verifications
                           where pledge_id = ? and deleted_at is null
                           group by (verified_at at time zone ?)::date
                           order by min(verified_at)""",
                        Long::class.java,
                        fixture.promise.id,
                        zone.id,
                    )
                    assertThat(countsByDay).containsExactly(1L, 2L)
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("물리 FK 없이 모든 논리 참조에 선두 인덱스를 둔다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    scalarReferenceColumnsHaveIndexesWithoutForeignKeys()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("같은 회원의 활성 모임 참여 중복을 DB가 거절한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    duplicateActiveMembershipIsRejected()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("모임의 활성 방장은 한 명만 허용한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    groupHasOnlyOneActiveOwner()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("나간 모임에 다시 참여하면 새 참여 IDX가 생긴다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    leavingAndRejoiningCreatesANewMembership()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("DB 연결과 시간 컬럼은 UTC를 사용하고 IDX는 varchar 13이다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    timestampsAreStoredWithTimeZoneAndConnectionsUseUtc()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        listOf(
            7 to 2,
            3 to 6,
            7 to 85,
        ).forEach { (weeklyDays, durationDays) ->
            test("DB가 주 ${weeklyDays}일 공약의 잘못된 기간 ${durationDays}일을 거절한다") {
                TransactionTemplate(transactionManager).executeWithoutResult { status ->
                    status.setRollbackOnly()
                    val promise = fixture().promise
                    assertThatThrownBy {
                        jdbcTemplate.update(
                            "update pledges set weekly_target_days = ?, ends_on = starts_on + ? where id = ?",
                            weeklyDays,
                            durationDays - 1,
                            promise.id,
                        )
                    }.isInstanceOf(DataIntegrityViolationException::class.java)
                }
            }
        }

        test("팩터리를 우회해도 잘못된 정원은 DB가 거절한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    databaseRejectsInvalidCapacityEvenWhenBypassingTheFactory()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("팩터리를 우회해도 잘못된 인증 내용은 DB가 거절한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    databaseRejectsInvalidVerificationContent()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("삭제한 엔티티는 기본 조회에서 숨긴다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    softDeletionHidesEveryDomainEntity()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("동시 수정이 공약 수정 횟수를 덮어쓰지 못한다") {
            concurrentPromiseRevisionsDoNotLoseTheRevisionCount()
        }

        test("모임 참여 엔티티로 회원과 모임의 다대다 관계를 해소한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    membershipResolvesBothDirectionsOfTheManyToManyRelationship()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("모든 응원 종류를 문자열로 저장하고 조회한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    allCheerTypesRoundTripAsStrings()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("최신 인증 조회에 정렬 인덱스를 사용한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                try {
                    latestVerificationQueryUsesItsOrderedIndex()
                } finally {
                    status.setRollbackOnly()
                }
            }
        }

        test("앞뒤 공백을 정리한 15글자의 모임 이름을 저장한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                status.setRollbackOnly()
                val group = persist(
                    Group.create(
                        "  " + "가".repeat(15) + "  ",
                        "ABCD1234",
                    ),
                )
                entityManager.flush()
                entityManager.clear()
                assertThat(
                    entityManager.find(
                        Group::class.java,
                        group.id,
                    ).name,
                ).isEqualTo("가".repeat(15))
            }
        }

        test("이모지가 있는 모임 이름은 직접 저장할 때도 거절한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                status.setRollbackOnly()
                assertThatThrownBy {
                    persist(
                        Group.create("모임😀", "ABCD1234"),
                    )
                    entityManager.flush()
                }
                    .isInstanceOf(jakarta.validation.ConstraintViolationException::class.java)
            }
        }

        test("이름이 16글자이면 저장 전에 Bean Validation이 거절한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                status.setRollbackOnly()
                assertThatThrownBy {
                    persist(
                        Group.create(
                            "가".repeat(16),
                            "ABCD1234",
                        ),
                    )
                    entityManager.flush()
                }.isInstanceOf(jakarta.validation.ConstraintViolationException::class.java)
            }
        }

        test("제어 문자가 있는 이름을 저장하지 않는다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                status.setRollbackOnly()
                assertThatThrownBy {
                    persist(
                        Group.create("줄\n바꿈", "ABCD1234"),
                    )
                    entityManager.flush()
                }.isInstanceOf(jakarta.validation.ConstraintViolationException::class.java)
            }
        }

        test("화면에 보이지 않는 문자만 있는 이름을 저장하지 않는다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                status.setRollbackOnly()
                assertThatThrownBy {
                    persist(
                        Group.create("\u200D", "ABCD1234"),
                    )
                    entityManager.flush()
                }.isInstanceOf(jakarta.validation.ConstraintViolationException::class.java)
            }
        }

        listOf("ABCDEFG", "ABCDEFGH1", "ABCD123O").forEach { invalidCode ->
            test("길이나 문자 규칙을 벗어난 초대 코드 ${invalidCode}는 저장할 수 없다") {
                TransactionTemplate(transactionManager).executeWithoutResult { status ->
                    status.setRollbackOnly()
                    assertThatThrownBy {
                        persist(
                            Group.create("테스트 모임", invalidCode),
                        )
                        entityManager.flush()
                    }.isInstanceOf(jakarta.validation.ConstraintViolationException::class.java)
                }
            }
        }

        test("논리 참조가 TSID 형식이 아니면 저장하지 않는다") {
            TransactionTemplate(transactionManager).executeWithoutResult { status ->
                status.setRollbackOnly()
                assertThatThrownBy {
                    persist(
                        GroupMember.create("invalid", "invalid"),
                    )
                    entityManager.flush()
                }.isInstanceOf(jakarta.validation.ConstraintViolationException::class.java)
            }
        }
    }

    private fun allEntitiesRoundTripThroughPostgresql() {
        val fixture = fixture()
        fixture.group.markAsEnded(ENDS_AT)
        fixture.group.markAsEnded(ENDS_AT.plusSeconds(1))
        assertThat(fixture.owner.timeZone).isNull()
        fixture.owner.updateTimeZone(ZoneId.of("Asia/Seoul"))
        fixture.owner.completeOnboarding()
        entityManager.flush()
        entityManager.clear()

        val group = entityManager.find(
            Group::class.java,
            fixture.group.id,
        )
        assertThat(group.name).isEqualTo("함께 실천")
        assertThat(group.inviteCode).isEqualTo("ABCD1234")
        assertThat(group.capacity).isEqualTo(10)
        assertThat(group.endedAt).isEqualTo(ENDS_AT)

        val member = entityManager.find(
            GroupMember::class.java,
            fixture.member.id,
        )
        assertThat(member.groupId).isEqualTo(group.id)
        assertThat(member.userId).isEqualTo(fixture.owner.id)
        assertThat(member.role).isEqualTo(GroupMemberRole.OWNER)
        assertThat(member.createdAt).isNotNull()

        val promise = entityManager.find(
            Promise::class.java,
            fixture.promise.id,
        )
        assertThat(promise.groupMemberId).isEqualTo(member.id)
        assertThat(promise.title).isEqualTo("매일 책 읽기")
        assertThat(promise.weeklyTargetDays).isEqualTo(7)
        assertThat(promise.dailyTargetCount).isEqualTo(2)
        assertThat(promise.startsOn).isEqualTo(STARTS_ON)
        assertThat(promise.endsOn).isEqualTo(ENDS_ON)
        assertThat(promise.revisionCount).isZero()

        val verification = entityManager.find(
            Verification::class.java,
            fixture.verification.id,
        )
        assertThat(verification.promiseId).isEqualTo(promise.id)
        assertThat(verification.content).isEqualTo(CONTENT)
        assertThat(verification.verifiedAt).isEqualTo(VERIFIED_AT)
        assertThat(verification.createdAt).isNotEqualTo(verification.verifiedAt)
        val memberZone = entityManager.find(
            User::class.java,
            fixture.owner.id,
        ).timeZone
        assertThat(memberZone).isEqualTo(ZoneId.of("Asia/Seoul"))
        assertThat(verification.verifiedAt.atZone(memberZone).toLocalDate().toString()).isEqualTo("2026-12-03")

        val promiseCheer = entityManager.find(
            Cheer::class.java,
            fixture.promiseCheer.id,
        )
        assertThat(promiseCheer.senderUserId).isEqualTo(fixture.friend.id)
        assertThat(promiseCheer.promiseId).isEqualTo(promise.id)
        assertThat(promiseCheer.verificationId).isNull()
        assertThat(promiseCheer.type).isEqualTo(CheerType.GREAT_JOB)
        val verificationCheer = entityManager.find(
            Cheer::class.java,
            fixture.verificationCheer.id,
        )
        assertThat(verificationCheer.verificationId).isEqualTo(verification.id)
        assertThat(verificationCheer.promiseId).isEqualTo(promise.id)
        assertThat(verificationCheer.type).isEqualTo(CheerType.CONGRATULATIONS)
        assertThat(
            entityManager.find(
                User::class.java,
                fixture.owner.id,
            ).onboardingCompleted,
        ).isTrue()

        for ((table, id) in listOf(
            "rooms" to group.id,
            "room_members" to member.id,
            "pledges" to promise.id,
            "verifications" to verification.id,
            "cheers" to promiseCheer.id,
        )) {
            assertThat(id).hasSize(13)
            assertThat(
                jdbcTemplate.queryForObject(
                    "select col_description(?::regclass, attnum) from pg_attribute where attrelid = ?::regclass and attname = 'id'",
                    String::class.java,
                    table,
                    table,
                ),
            )
                .endsWith("IDX")
        }
    }

    private fun scalarReferenceColumnsHaveIndexesWithoutForeignKeys() {
        assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from information_schema.table_constraints where constraint_schema = 'public' and constraint_type = 'FOREIGN KEY'",
                Int::class.java,
            ),
        ).isZero()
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
        val indexes = jdbcTemplate.queryForList(
            "select indexdef from pg_indexes where schemaname = 'public' and tablename = 'room_members'",
            String::class.java,
        ).filterNotNull()
        assertThat(indexes).anyMatch { it.contains("UNIQUE") && it.contains("(room_id, user_id)") && it.contains("WHERE") }
        assertThat(indexes).anyMatch { it.contains("UNIQUE") && it.contains("(room_id)") && it.contains("OWNER") }
    }

    private fun duplicateActiveMembershipIsRejected() {
        val fixture = fixture()
        assertThatThrownBy {
            persist(
                GroupMember.create(fixture.group.id, fixture.owner.id),
            )
            entityManager.flush()
        }.isInstanceOf(PersistenceException::class.java)
    }

    private fun groupHasOnlyOneActiveOwner() {
        val fixture = fixture()
        assertThatThrownBy {
            persist(
                GroupMember.create(fixture.group.id, fixture.friend.id, GroupMemberRole.OWNER),
            )
            entityManager.flush()
        }.isInstanceOf(PersistenceException::class.java)
    }

    private fun leavingAndRejoiningCreatesANewMembership() {
        val fixture = fixture()
        entityManager.remove(fixture.member)
        entityManager.flush()
        val rejoinedGroupMember = persist(
            GroupMember.create(fixture.group.id, fixture.owner.id, GroupMemberRole.OWNER),
        )
        entityManager.flush()
        entityManager.clear()

        assertThat(rejoinedGroupMember.id).isNotEqualTo(fixture.member.id)
        assertThat(
            entityManager.find(
                GroupMember::class.java,
                fixture.member.id,
            ),
        ).isNull()
        assertThat(
            entityManager.find(
                GroupMember::class.java,
                rejoinedGroupMember.id,
            ),
        ).isNotNull()
        assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from room_members where room_id = ?",
                Int::class.java,
                fixture.group.id,
            ),
        ).isEqualTo(2)
    }

    private fun timestampsAreStoredWithTimeZoneAndConnectionsUseUtc() {
        val fixture = fixture()
        assertThat(
            jdbcTemplate.queryForObject(
                "show timezone",
                String::class.java,
            ),
        ).isEqualTo("UTC")
        assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns where table_schema = 'public' and table_name in ('rooms','room_members','pledges','verifications','cheers') and data_type = 'timestamp without time zone'",
                Int::class.java,
            ),
        ).isZero()
        assertThat(
            jdbcTemplate.queryForObject(
                "select verified_at::text from verifications where id = ?",
                String::class.java,
                fixture.verification.id,
            ),
        )
            .endsWith("+00")
        val referenceColumns = jdbcTemplate.queryForList(
            "select character_maximum_length from information_schema.columns where table_schema = 'public' and table_name in ('rooms','room_members','pledges','verifications','cheers') and (column_name = 'id' or column_name like '%_id')",
            Int::class.java,
        )
        assertThat(referenceColumns).isNotEmpty().allMatch { it == 13 }
    }

    private fun databaseRejectsInvalidCapacityEvenWhenBypassingTheFactory() {
        val fixture = fixture()
        assertThatThrownBy {
            jdbcTemplate.update("update rooms set capacity = 11 where id = ?", fixture.group.id)
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    private fun databaseRejectsInvalidVerificationContent() {
        val fixture = fixture()
        assertThatThrownBy {
            jdbcTemplate.update("update verifications set content = '짧은 인증' where id = ?", fixture.verification.id)
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    private fun softDeletionHidesEveryDomainEntity() {
        val fixture = fixture()
        val entities = listOf(
            fixture.promiseCheer,
            fixture.verificationCheer,
            fixture.verification,
            fixture.promise,
            fixture.member,
            fixture.group,
        )
        entities.forEach(entityManager::remove)
        entityManager.flush()
        entityManager.clear()
        assertThat(
            entityManager.find(
                Group::class.java,
                fixture.group.id,
            ),
        ).isNull()
        assertThat(
            entityManager.find(
                GroupMember::class.java,
                fixture.member.id,
            ),
        ).isNull()
        assertThat(
            entityManager.find(
                Promise::class.java,
                fixture.promise.id,
            ),
        ).isNull()
        assertThat(
            entityManager.find(
                Verification::class.java,
                fixture.verification.id,
            ),
        ).isNull()
        assertThat(
            entityManager.find(
                Cheer::class.java,
                fixture.promiseCheer.id,
            ),
        ).isNull()
        assertThat(
            jdbcTemplate.queryForObject(
                "select version from pledges where id = ?",
                Long::class.java,
                fixture.promise.id,
            ),
        ).isEqualTo(1L)
    }

    private fun concurrentPromiseRevisionsDoNotLoseTheRevisionCount() {
        val transactionTemplate = TransactionTemplate(transactionManager)
        val fixture = requireNotNull(transactionTemplate.execute { fixture() })
        val firstEntityManager = entityManagerFactory.createEntityManager()
        val secondEntityManager = entityManagerFactory.createEntityManager()
        try {
            firstEntityManager.transaction.begin()
            secondEntityManager.transaction.begin()
            val firstPromise = firstEntityManager.find(
                Promise::class.java,
                fixture.promise.id,
            )
            val secondPromise = secondEntityManager.find(
                Promise::class.java,
                fixture.promise.id,
            )
            firstPromise.revise(fixture.member.id, "첫 번째 수정", 7, 1, STARTS_ON, ENDS_ON, STARTS_ON)
            firstEntityManager.transaction.commit()
            secondPromise.revise(fixture.member.id, "두 번째 수정", 7, 1, STARTS_ON, ENDS_ON, STARTS_ON)
            assertThatThrownBy { secondEntityManager.transaction.commit() }.isInstanceOf(RollbackException::class.java)
            assertThat(
                jdbcTemplate.queryForObject(
                    "select revision_count from pledges where id = ?",
                    Int::class.java,
                    fixture.promise.id,
                ),
            ).isEqualTo(1)
        } finally {
            if (firstEntityManager.transaction.isActive) {
                firstEntityManager.transaction.rollback()
            }
            if (secondEntityManager.transaction.isActive) {
                secondEntityManager.transaction.rollback()
            }
            firstEntityManager.close()
            secondEntityManager.close()
            transactionTemplate.executeWithoutResult {
                jdbcTemplate.update("delete from cheers where pledge_id = ?", fixture.promise.id)
                jdbcTemplate.update("delete from verifications where pledge_id = ?", fixture.promise.id)
                jdbcTemplate.update("delete from pledges where id = ?", fixture.promise.id)
                jdbcTemplate.update("delete from room_members where room_id = ?", fixture.group.id)
                jdbcTemplate.update("delete from rooms where id = ?", fixture.group.id)
                jdbcTemplate.update("delete from users where id in (?, ?)", fixture.owner.id, fixture.friend.id)
            }
        }
    }

    private fun membershipResolvesBothDirectionsOfTheManyToManyRelationship() {
        val fixture = fixture()
        val otherGroup = persist(
            Group.create("두 번째 모임", "EFGH5678", 10),
        )
        persist(
            GroupMember.create(otherGroup.id, fixture.friend.id, GroupMemberRole.OWNER),
        )
        persist(
            GroupMember.create(otherGroup.id, fixture.owner.id),
        )
        persist(
            GroupMember.create(fixture.group.id, fixture.friend.id),
        )
        entityManager.flush()
        assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from room_members where user_id = ? and deleted_at is null",
                Int::class.java,
                fixture.owner.id,
            ),
        ).isEqualTo(2)
        assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from room_members where room_id = ? and deleted_at is null",
                Int::class.java,
                fixture.group.id,
            ),
        ).isEqualTo(2)
    }

    private fun allCheerTypesRoundTripAsStrings() {
        val fixture = fixture()
        for (type in CheerType.entries) {
            val cheer = persist(
                Cheer.create(fixture.friend.id, fixture.promise.id, type),
            )
            entityManager.flush()
            entityManager.detach(cheer)
            assertThat(
                entityManager.find(
                    Cheer::class.java,
                    cheer.id,
                ).type,
            ).isEqualTo(type)
        }
    }

    private fun latestVerificationQueryUsesItsOrderedIndex() {
        val fixture = fixture()
        jdbcTemplate.update(
            "insert into verifications (id, pledge_id, content, verified_at, created_at, updated_at) select lpad(upper(to_hex(n)), 13, '0'), ?, ?, timestamptz '2026-12-02 00:00:00+00' + n * interval '1 second', now(), now() from generate_series(1, 10000) as n",
            fixture.promise.id,
            CONTENT,
        )
        jdbcTemplate.execute("analyze verifications")
        val plan = jdbcTemplate.queryForList(
            "explain (costs off) select id, verified_at from verifications where pledge_id = ? and deleted_at is null order by verified_at desc, id desc limit 20",
            String::class.java,
            fixture.promise.id,
        ).filterNotNull().joinToString("\n")
        assertThat(plan).contains("Index Scan").doesNotContain("Seq Scan")
    }

    private fun fixture(): Fixture {
        val owner = persist(
            User.create(SocialProvider.GOOGLE, "entity-owner", "엔티티 회원", "엔티티 회원"),
        )
        val friend = persist(
            User.create(SocialProvider.GOOGLE, "entity-friend", "엔티티 친구", "엔티티 친구"),
        )
        val group = persist(
            Group.create(" 함께 실천 ", "ABCD1234", 10),
        )
        val member = persist(
            GroupMember.create(group.id, owner.id, GroupMemberRole.OWNER),
        )
        val promise = persist(
            Promise.create(member.id, "매일 책 읽기", 7, 2, STARTS_ON, ENDS_ON, STARTS_ON),
        )
        val verification = persist(
            Verification.create(promise.id, CONTENT, VERIFIED_AT),
        )
        val promiseCheer = persist(
            Cheer.create(friend.id, promise.id, CheerType.GREAT_JOB),
        )
        val verificationCheer = persist(
            Cheer.create(friend.id, verification, CheerType.CONGRATULATIONS),
        )
        entityManager.flush()

        return Fixture(owner, friend, group, member, promise, verification, promiseCheer, verificationCheer)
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
        val group: Group,
        val member: GroupMember,
        val promise: Promise,
        val verification: Verification,
        val promiseCheer: Cheer,
        val verificationCheer: Cheer,
    )

    companion object {
        private val STARTS_ON = LocalDate.of(2026, 12, 2)
        private val ENDS_ON = STARTS_ON.plusDays(27)
        private val ENDS_AT = Instant.parse("2026-12-29T15:00:00Z")
        private val VERIFIED_AT = Instant.parse("2026-12-02T15:15:00Z")
        private const val CONTENT = "오늘도 책을 읽고 약속한 목표를 끝까지 실천했습니다."
    }
}
