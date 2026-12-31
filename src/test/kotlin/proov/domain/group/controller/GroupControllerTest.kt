package proov.domain.group.controller

import proov.fixtures.verificationCheerFixture
import proov.fixtures.sendCheerRequestFixture
import proov.fixtures.promiseCheerFixture
import proov.domain.cheer.enums.CheerType
import com.ninjasquad.springmockk.MockkSpyBean
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import jakarta.persistence.EntityManager
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.cheer.entity.Cheer
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.policy.InviteCodePolicy
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.promise.entity.Promise
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.domain.verification.entity.Verification
import proov.fixtures.GroupFixture
import proov.fixtures.createGroupRequestFixture
import proov.fixtures.promiseFixture
import proov.fixtures.userFixture
import proov.fixtures.verificationFixture
import proov.global.exception.ErrorCode
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class GroupControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val groupRepository: GroupRepository,
    @Autowired private val memberRepository: GroupMemberRepository,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val transactions: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    @field:MockkSpyBean
    private lateinit var codeGenerator: InviteCodeGenerator

    private var userSequence = 0
    private val today = LocalDate.of(2026, 12, 12)

    init {
        beforeTest {
            userSequence = 0
            clearMocks(codeGenerator)
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("POST /api/v1/groups") {
            test("초대 코드 이력은 통일한 테이블명으로 실제 PostgreSQL에 생성된다") {
                database.queryForList(
                    "select tablename from pg_tables where schemaname = 'public' and tablename like 'issued%code%' order by tablename",
                    String::class.java,
                ) shouldBe listOf("issued_invite_codes")
            }

            test("모임에 참여하지 않은 회원도 내 프로필을 조회할 수 있다") {
                val userId = createUser()

                groupRepository.count() shouldBe 0L
                mockMvc.get("/api/v1/users/me") {
                    with(jwt().jwt { it.subject(userId) })
                }.andReturn().response.status shouldBe 200
            }

            test("모임 이름의 앞뒤 공백을 제거하고 중간 연속 공백은 하나로 저장한다") {
                val response = create(
                    createUser(),
                    mapOf("name" to "  루     부  "),
                )

                response.status shouldBe 201
                groupRepository.findById(data(response).id()).orElseThrow().name shouldBe "루 부"
                data(response).path("groupName").asString() shouldBe "루 부"
            }

            test("공백을 정리한 이름을 기준으로 15자 제한을 검사한다") {
                val firstWord = "가".repeat(7)
                val lastWord = "나".repeat(7)
                val response = create(
                    createUser(),
                    mapOf("name" to "  " + firstWord + " ".repeat(20) + lastWord + "  "),
                )

                response.status shouldBe 201
                groupRepository.findById(data(response).id()).orElseThrow().name shouldBe firstWord + " " + lastWord
            }

            test("원문 100자 제한은 입력에만 적용하고 정규화로 길어진 이름은 저장한다") {
                val owner = createUser()
                assertError(create(owner, mapOf("name" to " ".repeat(100) + "가")), ErrorCode.INVALID_INPUT)

                // U+0344는 NFC에서 결합 문자 두 개로 풀린다. 원문 56자가 DB에서는 111자로 늘어난다.
                val response = create(owner, mapOf("name" to "가" + "\u0344".repeat(55)))

                response.status shouldBe 201
                val stored = groupRepository.findById(data(response).id()).orElseThrow()
                stored.name shouldBe "가" + "\u0308\u0301".repeat(55)
            }

            test("모임 이름에 한글과 영문, 숫자, 특수문자는 허용한다") {
                create(
                    createUser(),
                    mapOf("name" to "모임_AB12!#"),
                ).status shouldBe 201
            }

            test("숫자 키캡 이모지도 모임 이름으로 사용할 수 없다") {
                assertError(
                    create(
                        createUser(),
                        mapOf("name" to "모임1️⃣"),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("모임과 방장 참여를 저장하고 생성 완료 화면의 모임 ID와 이름, 초대 코드를 반환한다") {
                val owner = createUser()
                val response = create(owner)
                response.status shouldBe 201

                val createdGroup = data(response)
                createdGroup.properties().map { it.key }.toSet() shouldBe setOf("groupId", "groupName", "inviteCode")
                createdGroup.id().length shouldBe 13
                createdGroup.code().length shouldBe InviteCodePolicy.LENGTH
                groupRepository.findById(createdGroup.id()).orElseThrow().inviteCode shouldBe createdGroup.code()

                val membership = requireNotNull(memberRepository.findByGroupIdAndUserId(createdGroup.id(), owner))
                membership.id.length shouldBe 13
                membership.role shouldBe GroupMemberRole.OWNER
                memberRepository.countByGroupId(createdGroup.id()) shouldBe 1L
            }

            test("정원을 생략하면 방장을 포함해 한 명으로 생성한다") {
                val response = create(createUser(), mapOf("name" to "한 명 모임"))

                response.status shouldBe 201
                groupRepository.findById(data(response).id()).orElseThrow().capacity shouldBe 1
            }

            test("다른 모임과 같은 이름을 사용할 수 있다") {
                val userId = createUser()
                create(userId).status shouldBe 201
                create(userId).status shouldBe 201
                groupRepository.count() shouldBe 2L
            }

            test("정원 0은 거절하고 모임과 참여를 저장하지 않는다") {
                assertError(
                    create(
                        createUser(),
                        mapOf(
                            "name" to "모임",
                            "capacity" to 0,
                        ),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
                groupRepository.count() shouldBe 0L
                memberRepository.count() shouldBe 0L
            }

            test("정원 11은 거절한다") {
                assertError(
                    create(
                        createUser(),
                        mapOf(
                            "name" to "모임",
                            "capacity" to 11,
                        ),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("모임 이름에 이모지 조합을 사용할 수 없다") {
                assertError(
                    create(
                        createUser(),
                        mapOf("name" to "모임👨‍👩‍👧‍👦"),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("이름이 16글자이면 거절한다") {
                assertError(
                    create(
                        createUser(),
                        mapOf("name" to "가".repeat(16)),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("이름이 null이면 거절한다") {
                assertError(
                    create(
                        createUser(),
                        mapOf("name" to null),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("공백 이름은 거절한다") {
                assertError(
                    create(
                        createUser(),
                        mapOf("name" to "   "),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("로그인하지 않은 요청은 401이다") {
                assertError(
                    create(null),
                    ErrorCode.UNAUTHORIZED,
                )
            }

            test("이미 발급한 코드는 건너뛰고 다음 후보로 모임을 생성한다") {
                val userId = createUser()
                val existingGroup = data(create(userId))
                clearMocks(codeGenerator)
                every { codeGenerator.generate() } returnsMany listOf(
                    existingGroup.path("inviteCode").asString(),
                    "ABCD1234",
                )

                val response = create(userId)

                response.status shouldBe 201
                data(response).path("inviteCode").asString() shouldBe "ABCD1234"
                groupRepository.count() shouldBe 2L
                memberRepository.count() shouldBe 2L
                verify(exactly = 2) { codeGenerator.generate() }
            }

            test("기존 모임의 코드와 폐기 이력은 건너뛰고 I, L, O, U가 있는 코드를 발급한다") {
                val owner = createUser()
                val legacyGroup = data(create(owner))
                database.update("delete from issued_invite_codes where code = ?", legacyGroup.code())
                database.update("insert into issued_invite_codes (code, created_at, updated_at) values (?, statement_timestamp(), statement_timestamp())", "RETIRED1")
                every { codeGenerator.generate() } returnsMany listOf(legacyGroup.code(), "RETIRED1", "ILOU1234")

                val created = data(create(owner))
                created.code() shouldBe "ILOU1234"
                val member = createUser()
                data(getInviteCodeInfo(member, "ilou1234")).id() shouldBe created.id()
                join(member, "ILOU1234").status shouldBe 200
            }

            test("코드 충돌이 반복되면 제한된 횟수 후 503이며 반쪽 모임을 남기지 않는다") {
                val userId = createUser()
                val code = data(create(userId)).path("inviteCode").asString()
                clearMocks(codeGenerator)
                every { codeGenerator.generate() } returns code

                assertError(
                    create(userId),
                    ErrorCode.INVITE_CODE_GENERATION_FAILED,
                )

                groupRepository.count() shouldBe 1L
                memberRepository.count() shouldBe 1L
                verify(exactly = 3) { codeGenerator.generate() }
            }

            test("동시에 같은 코드를 발급해도 한 모임만 만들어지고 다른 요청은 중복 코드를 저장하지 않는다") {
                val firstOwner = createUser()
                val secondOwner = createUser()
                every { codeGenerator.generate() } returns "SHARED01"

                parallel(
                    { create(firstOwner) },
                    { create(secondOwner) },
                ).map { it.status }.shouldContainExactlyInAnyOrder(201, 503)

                groupRepository.count() shouldBe 1L
                memberRepository.count() shouldBe 1L
                database.queryForObject(
                    "select count(*) from issued_invite_codes where code = ?",
                    Long::class.java,
                    "SHARED01",
                ) shouldBe 1L
            }
        }

        context("POST /api/v1/groups/invitations") {
            test("최초 코드 조회에서 화면에 필요한 정보를 모두 반환하고 참여는 저장하지 않는다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner, createGroupRequestFixture(name = "운동 모임", capacity = 3)))

                val response = getInviteCodeInfo(viewer, "  " + group.code().lowercase() + "  ")

                response.status shouldBe 200
                val info = data(response)
                info.properties().map { it.key }.toSet() shouldBe setOf(
                    "groupId",
                    "groupName",
                    "ownerNickname",
                    "maxMemberCount",
                    "currentMemberCount",
                    "isAlreadyJoined",
                    "isFull",
                )
                info.id() shouldBe group.id()
                info.path("groupName").asString() shouldBe "운동 모임"
                info.path("ownerNickname").asString() shouldBe "모임회원1"
                info.path("maxMemberCount").asInt() shouldBe 3
                info.path("currentMemberCount").asLong() shouldBe 1L
                info.path("isAlreadyJoined").asBoolean() shouldBe false
                info.path("isFull").asBoolean() shouldBe false
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
            }

            test("만석인 모임도 최초 조회는 성공하고 만석 여부를 준다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 1)))

                val resolved = getInviteCodeInfo(viewer, group.code())
                resolved.status shouldBe 200
                data(resolved).id() shouldBe group.id()
                data(resolved).path("isFull").asBoolean() shouldBe true
                data(resolved).path("isAlreadyJoined").asBoolean() shouldBe false
                memberRepository.countByGroupId(group.id()) shouldBe 1L
            }

            test("이미 참여한 회원도 최초 조회에서 내 참여 여부와 만석 여부를 함께 읽는다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 2)))
                join(viewer, group.code(), group.id()).status shouldBe 200

                val response = getInviteCodeInfo(viewer, group.code())

                response.status shouldBe 200
                val info = data(response)
                info.path("currentMemberCount").asLong() shouldBe 2L
                info.path("maxMemberCount").asInt() shouldBe 2
                info.path("isAlreadyJoined").asBoolean() shouldBe true
                info.path("isFull").asBoolean() shouldBe true
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("일치하는 코드가 없는 경우와 입력 형식 오류를 구분한다") {
                val viewer = createUser()

                assertError(getInviteCodeInfo(viewer, "NOEXIST1"), ErrorCode.INVITE_CODE_NOT_FOUND)
                assertError(getInviteCodeInfo(viewer, "bad-code"), ErrorCode.INVALID_INPUT)
            }

            test("종료된 모임의 코드는 입장할 모임으로 안내하지 않는다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner))
                database.update("update groups set ended_at = now() where id = ?", group.id())

                assertError(getInviteCodeInfo(viewer, group.code()), ErrorCode.INVITE_CODE_NOT_FOUND)
                memberRepository.countByGroupId(group.id()) shouldBe 1L
            }
        }

        context("초대 코드 입력과 모임 정보 조회") {
            test("초대 코드의 앞뒤 공백과 소문자를 보정해 모임을 확인한다") {
                val owner = createUser()
                val stranger = createUser()
                val group = data(create(owner))

                val response = getInviteCodeInfo(
                    stranger,
                    "  " + group.code().lowercase() + "  ",
                )

                response.status shouldBe 200
                data(response).path("groupId").asString() shouldBe group.id()
                data(response).path("ownerNickname").asString() shouldBe "모임회원1"
                data(response).path("currentMemberCount").asLong() shouldBe 1L
                data(response).path("isAlreadyJoined").asBoolean() shouldBe false
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                memberRepository.findByGroupIdAndUserId(group.id(), stranger) shouldBe null
            }

            test("정원이 찬 모임도 조회는 성공하고 가입 불가 정보만 반환한다") {
                val owner = createUser()
                val stranger = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 1)))

                val response = getInviteCodeInfo(stranger, group.code())

                response.status shouldBe 200
                data(response).path("isFull").asBoolean() shouldBe true
                data(response).path("isAlreadyJoined").asBoolean() shouldBe false
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                memberRepository.findByGroupIdAndUserId(group.id(), stranger) shouldBe null
            }

            test("가입 직후 초대 확인의 참여 여부와 현재 인원, 만석 여부가 일치한다") {
                val owner = createUser()
                val member = createUser()
                val code = data(create(owner, mapOf("name" to "모임", "capacity" to 2))).code()

                join(member, code).status shouldBe 200

                val info = data(getInviteCodeInfo(member, code))
                info.path("currentMemberCount").asLong() shouldBe 2L
                info.path("isAlreadyJoined").asBoolean() shouldBe true
                info.path("isFull").asBoolean() shouldBe true
                info.path("ownerNickname").asString() shouldBe "모임회원1"
            }

            test("존재하지 않는 모임의 초대 정보는 404이다") {
                assertError(
                    getInviteCodeInfo(
                        createUser(),
                        "Z".repeat(InviteCodePolicy.LENGTH),
                    ),
                    ErrorCode.INVITE_CODE_NOT_FOUND,
                )
            }

            test("형식이 잘못된 초대 코드는 400이다") {
                val userId = createUser()
                assertError(
                    getInviteCodeInfo(userId, "bad-code"),
                    ErrorCode.INVALID_INPUT,
                )
                assertError(
                    getInviteCodeInfo(userId, "ABCD123"),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("영문과 숫자 이외의 문자는 대문자로 바뀌어도 조회와 가입에서 거절한다") {
                val member = createUser()
                val invalidCode = "ABC1234ı"

                assertError(getInviteCodeInfo(member, invalidCode), ErrorCode.INVALID_INPUT)
                assertError(join(member, invalidCode), ErrorCode.INVALID_INPUT)
            }

            test("8자리를 넘는 초대 코드는 거절한다") {
                assertError(
                    getInviteCodeInfo(
                        createUser(),
                        "A".repeat(12),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("빈 초대 코드는 400이다") {
                assertError(
                    getInviteCodeInfo(
                        createUser(),
                        "",
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }
        }

        context("POST /api/v1/groups/{groupId}/members") {
            test("입장 성공 결과와 이동할 모임 ID를 반환하고 참여 역할은 DB에서 관리한다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))

                val response = join(member, group.code())

                assertJoinSuccess(response)
                val joined = data(response)
                joined.properties().map { it.key }.toSet() shouldBe setOf("groupId")
                joined.id() shouldBe group.id()
                val membership = requireNotNull(memberRepository.findByGroupIdAndUserId(group.id(), member))
                membership.role shouldBe GroupMemberRole.MEMBER
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("이미 가입한 요청은 같은 모임으로 이동하고 참여를 중복 저장하지 않는다") {
                val owner = createUser()
                val member = createUser()
                val group = data(
                    create(
                        owner,
                        createGroupRequestFixture(capacity = 2),
                    ),
                )
                val first = data(
                    join(
                        member,
                        group.code(),
                    ),
                )
                val membershipId = requireNotNull(memberRepository.findByGroupIdAndUserId(group.id(), member)).id

                val second = data(
                    join(
                        member,
                        group.code(),
                    ),
                )

                second.id() shouldBe first.id()
                memberRepository.findByGroupIdAndUserId(group.id(), member)?.id shouldBe membershipId
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("정원이 찬 모임에는 새 회원이 가입할 수 없다") {
                val owner = createUser()
                val member = createUser()
                val group = data(
                    create(
                        owner,
                        createGroupRequestFixture(capacity = 1),
                    ),
                )

                val response = join(member, group.code())

                assertJoinError(response, ErrorCode.GROUP_CAPACITY_REACHED)
                val info = data(response).path("groupInfo")
                data(response).properties().map { it.key }.toSet() shouldBe setOf("groupInfo")
                info.properties().map { it.key }.toSet() shouldBe setOf(
                    "groupId",
                    "groupName",
                    "ownerNickname",
                    "maxMemberCount",
                    "currentMemberCount",
                    "isAlreadyJoined",
                    "isFull",
                )
                info.id() shouldBe group.id()
                info.path("currentMemberCount").asLong() shouldBe 1L
                info.path("maxMemberCount").asInt() shouldBe 1
                info.path("isFull").asBoolean() shouldBe true
                memberRepository.findByGroupIdAndUserId(group.id(), member) shouldBe null
            }

            test("미리보기 후 다른 회원이 마지막 자리에 가입하면 입장을 거절하고 최신 인원과 정원을 반환한다") {
                val owner = createUser()
                val viewer = createUser()
                val otherMember = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 2)))
                val code = group.code()

                val info = data(getInviteCodeInfo(viewer, code))
                info.path("currentMemberCount").asLong() shouldBe 1L
                info.path("isFull").asBoolean() shouldBe false

                join(otherMember, code).status shouldBe 200

                val response = join(viewer, code)
                assertJoinError(response, ErrorCode.GROUP_CAPACITY_REACHED)
                data(response).path("groupInfo").path("currentMemberCount").asLong() shouldBe 2L
                memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("마지막 한 자리에 동시 가입해도 정원을 넘지 않는다") {
                val owner = createUser()
                val firstMember = createUser()
                val secondMember = createUser()
                val group = data(
                    create(
                        owner,
                        createGroupRequestFixture(capacity = 2),
                    ),
                )

                val joinResponses = parallel(
                    {
                        join(
                            firstMember,
                            group.code(),
                        )
                    },
                    {
                        join(
                            secondMember,
                            group.code(),
                        )
                    },
                )

                joinResponses.map { it.status }.shouldContainExactlyInAnyOrder(200, 409)
                joinResponses.map { jsonMapper.readTree(it.contentAsString).path("code").asString() }
                    .shouldContainExactlyInAnyOrder("OK", "GROUP_CAPACITY_REACHED")
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("같은 회원이 동시에 가입해도 활성 참여는 하나다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))

                parallel(
                    {
                        join(
                            member,
                            group.code(),
                        )
                    },
                    {
                        join(
                            member,
                            group.code(),
                        )
                    },
                )
                    .forEach { assertJoinSuccess(it) }
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("미리보기 후 코드가 교체되면 기존 코드는 거절되고 새 코드로 가입할 수 있다") {
                val owner = createUser()
                val viewer = createUser()
                val previousCode = "OLDCODE1"
                val currentCode = "NEWCODE2"
                every { codeGenerator.generate() } returns previousCode
                val group = data(create(owner))

                getInviteCodeInfo(viewer, previousCode).status shouldBe 200
                transactions.executeWithoutResult {
                    val lockedGroup = requireNotNull(groupRepository.findLockedById(group.id()))
                    lockedGroup.replaceInviteCode(currentCode)
                }
                database.update("update groups set name = ?, capacity = ? where id = ?", "변경된 모임", 2, group.id())

                assertError(getInviteCodeInfo(viewer, previousCode), ErrorCode.INVITE_CODE_NOT_FOUND)
                val response = join(viewer, previousCode, group.id())
                assertJoinError(response, ErrorCode.INVITE_CODE_CHANGED)
                data(response).path("groupInfo").path("groupName").asString() shouldBe "변경된 모임"
                data(response).path("groupInfo").path("maxMemberCount").asInt() shouldBe 2
                data(response).path("groupInfo").has("inviteCode") shouldBe false
                memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
                assertJoinSuccess(join(viewer, currentCode))
            }

            test("만석 입장 응답에 판정 시점의 이름과 정원을 담아 추가 조회 없이 화면을 갱신한다") {
                val owner = createUser()
                val viewer = createUser()
                val otherMember = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 3)))
                val resolved = getInviteCodeInfo(viewer, group.code())
                val groupId = data(resolved).id()

                data(resolved).path("isFull").asBoolean() shouldBe false
                join(otherMember, group.code(), groupId).status shouldBe 200
                database.update("update groups set name = ?, capacity = ? where id = ?", "바뀐 모임", 2, groupId)

                val response = join(viewer, group.code(), groupId)
                assertJoinError(response, ErrorCode.GROUP_CAPACITY_REACHED)
                val refreshed = data(response).path("groupInfo")
                refreshed.path("groupName").asString() shouldBe "바뀐 모임"
                refreshed.path("maxMemberCount").asInt() shouldBe 2
                refreshed.path("currentMemberCount").asLong() shouldBe 2L
                refreshed.path("isFull").asBoolean() shouldBe true
                refreshed.path("isAlreadyJoined").asBoolean() shouldBe false
                memberRepository.findByGroupIdAndUserId(groupId, viewer) shouldBe null
            }

            test("최초 조회한 이름과 정원이 달라져도 입장 시 자리가 남아 있으면 같은 모임에 참여한다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner, createGroupRequestFixture(name = "처음 모임", capacity = 3)))
                val firstInfo = data(getInviteCodeInfo(viewer, group.code()))
                database.update("update groups set name = ?, capacity = ? where id = ?", "바뀐 모임", 2, firstInfo.id())

                val response = join(viewer, group.code(), firstInfo.id())

                response.status shouldBe 200
                data(response).id() shouldBe firstInfo.id()
                val latestInfo = data(getInviteCodeInfo(viewer, group.code()))
                latestInfo.path("groupName").asString() shouldBe "바뀐 모임"
                latestInfo.path("maxMemberCount").asInt() shouldBe 2
                latestInfo.path("currentMemberCount").asLong() shouldBe 2L
                latestInfo.path("isAlreadyJoined").asBoolean() shouldBe true
                latestInfo.path("isFull").asBoolean() shouldBe true
            }

            test("조회 후 종료된 모임은 입장을 거절하고 종료 결과 코드와 안내 문구를 준다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner))
                val groupId = data(getInviteCodeInfo(viewer, group.code())).id()

                database.update("update groups set name = ?, capacity = ?, ended_at = now() where id = ?", "종료된 모임", 2, groupId)

                val response = join(viewer, group.code(), groupId)
                assertJoinError(response, ErrorCode.GROUP_ENDED)
                data(response).path("groupInfo").id() shouldBe groupId
                data(response).path("groupInfo").path("groupName").asString() shouldBe "종료된 모임"
                data(response).path("groupInfo").path("maxMemberCount").asInt() shouldBe 2
                data(response).path("groupInfo").path("isFull").asBoolean() shouldBe false
                memberRepository.findByGroupIdAndUserId(groupId, viewer) shouldBe null
                groupRepository.count() shouldBe 1L
            }

            test("다른 모임의 유효한 코드를 섞어 보내도 확인한 모임이 바뀌거나 새로 가입되지 않는다") {
                val owner = createUser()
                val anotherOwner = createUser()
                val viewer = createUser()
                val group = data(create(owner))
                val anotherGroup = data(create(anotherOwner))

                val response = join(viewer, anotherGroup.code(), group.id())
                assertJoinError(response, ErrorCode.INVITE_CODE_CHANGED)
                data(response).path("groupInfo").id() shouldBe group.id()
                data(response).path("groupInfo").has("inviteCode") shouldBe false
                memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
                memberRepository.findByGroupIdAndUserId(anotherGroup.id(), viewer) shouldBe null
            }

            test("입장 성공 뒤 코드가 바뀌고 모임이 종료돼도 재요청은 같은 모임으로 이동한다") {
                val owner = createUser()
                val member = createUser()
                val stranger = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 2)))
                val first = data(join(member, group.code(), group.id()))
                val membershipId = requireNotNull(memberRepository.findByGroupIdAndUserId(group.id(), member)).id
                database.update("update groups set invite_code = ?, ended_at = now() where id = ?", "CHANGED1", group.id())

                val replay = join(member, group.code(), group.id())

                replay.status shouldBe 200
                data(replay).id() shouldBe first.id()
                memberRepository.findByGroupIdAndUserId(group.id(), member)?.id shouldBe membershipId
                memberRepository.countByGroupId(group.id()) shouldBe 2L
                assertJoinError(join(stranger, group.code(), group.id()), ErrorCode.GROUP_ENDED)
            }

            test("코드 교체가 모임 행을 잠그고 있으면 입장은 기다린 뒤 변경된 코드를 검사한다") {
                val ownerUserId = createUser("모임장")
                val group = createGroup(ownerUserId)
                val newcomerUserId = createUser("새 회원")

                val response = requestDuringGroupChange(
                    changeGroup = { reissueInviteCode(ownerUserId, group.groupId).status shouldBe 200 },
                    request = { join(newcomerUserId, group.inviteCode, group.groupId) },
                )

                assertJoinError(response, ErrorCode.INVITE_CODE_CHANGED)
                memberRepository.findByGroupIdAndUserId(group.groupId, newcomerUserId) shouldBe null
            }

            test("입장은 모임 ID의 형식과 관계없이 일치하는 모임이 없으면 404이다") {
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner))

                assertError(join(viewer, group.code(), "invalid"), ErrorCode.GROUP_NOT_FOUND)
                assertError(join(viewer, group.code(), "0000000000000"), ErrorCode.GROUP_NOT_FOUND)
            }

            test("최초 조회와 입장 API는 로그인 없이 호출할 수 없다") {
                val owner = createUser()
                val group = data(create(owner))

                assertError(postCode("/api/v1/groups/invitations", null, group.code()), ErrorCode.UNAUTHORIZED)
                assertError(postCode("/api/v1/groups/${group.id()}/members", null, group.code()), ErrorCode.UNAUTHORIZED)
            }

            test("종료된 모임의 최초 조회는 사용 불가 코드이며 입장 시도는 종료 결과를 반환한다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))
                database.update(
                    "update groups set ended_at = now() where id = ?",
                    group.id(),
                )

                assertJoinError(
                    join(
                        member,
                        group.code(),
                    ),
                    ErrorCode.GROUP_ENDED,
                )
                assertError(
                    getInviteCodeInfo(
                        member,
                        group.code(),
                    ),
                    ErrorCode.INVITE_CODE_NOT_FOUND,
                )
            }
        }

        context("API별 초대 코드 요청 검증") {
            listOf(
                "/api/v1/groups/invitations",
                "/api/v1/groups/{groupId}/members",
            ).forEach { apiPath ->
                test("$apiPath 요청은 코드 누락과 null, 빈 값, 과도한 길이, 형식 오류를 거절한다") {
                    val owner = createUser()
                    val viewer = createUser()
                    val group = data(create(owner))
                    val path = apiPath.replace("{groupId}", group.id())
                    val invalidRequests = listOf<Map<String, String?>>(
                        emptyMap(),
                        mapOf("inviteCode" to null),
                        mapOf("inviteCode" to ""),
                        mapOf("inviteCode" to " ".repeat(InviteCodePolicy.MAX_INPUT_LENGTH + 1)),
                        mapOf("inviteCode" to "ABC1234ı"),
                    )

                    invalidRequests.forEach { request ->
                        assertError(postInvitationRequest(path, viewer, request), ErrorCode.INVALID_INPUT)
                    }

                    memberRepository.countByGroupId(group.id()) shouldBe 1L
                    memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
                }
            }
        }

        test("토큰의 회원 ID가 등록된 회원이 아니면 모임 생성과 입장에서 참여를 저장하지 않는다") {
            val owner = createUser()
            val group = data(create(owner))

            assertError(create("unregistered-user"), ErrorCode.UNAUTHORIZED)
            assertError(join("unregistered-user", group.code(), group.id()), ErrorCode.UNAUTHORIZED)
            groupRepository.count() shouldBe 1L
            memberRepository.countByGroupId(group.id()) shouldBe 1L
        }

        test("현재 초대 코드 조회는 invite-code 경로만 제공하고 이전 경로는 제공하지 않는다") {
            val owner = createUser()
            val group = data(create(owner))

            val inviteCodeResponse = mockMvc.get("/api/v1/groups/${group.id()}/invite-code") {
                with(jwt().jwt { it.subject(owner) })
            }.andReturn().response
            inviteCodeResponse.status shouldBe 200
            data(inviteCodeResponse).path("inviteCode").asString() shouldBe group.code()

            assertError(
                mockMvc.get("/api/v1/groups/${group.id()}/invitation-code") {
                    with(jwt().jwt { it.subject(owner) })
                }.andReturn().response,
                ErrorCode.RESOURCE_NOT_FOUND,
            )
            assertError(
                postCode("/api/v1/groups/${group.id()}/invitations", owner, group.code()),
                ErrorCode.RESOURCE_NOT_FOUND,
            )
        }
        context("GET /api/v1/groups") {
            test("진행 중인 모임을 내가 만들거나 참가한 최신순으로 반환한다") {
                val viewerUserId = createUser("조회 회원")
                val ownerUserId = createUser("다른 모임장")
                val firstGroup = createGroup(ownerUserId, "먼저 만든 모임")
                val secondGroup = createGroup(ownerUserId, "나중에 만든 모임")
                createGroup(viewerUserId, "내가 만든 모임")
                endGroup(createGroup(viewerUserId, "종료된 모임").groupId, clock.instant())

                // 모임이 만들어진 순서와 반대로 참가해 정렬 기준이 내 참가 시각임을 확인한다.
                joinGroup(secondGroup.groupId, viewerUserId)
                joinGroup(firstGroup.groupId, viewerUserId)

                val groupNames = listOf("먼저 만든 모임", "나중에 만든 모임", "내가 만든 모임")
                groupCards(viewerUserId).texts("groupName") shouldBe groupNames
                groupCards(viewerUserId, "ONGOING").texts("groupName") shouldBe groupNames
            }

            test("종료된 모임은 종료 최신순으로 반환하고 진행 중인 모임과 섞지 않는다") {
                val viewerUserId = createUser("조회 회원")
                val firstGroup = createGroup(viewerUserId, "먼저 만든 모임")
                val secondGroup = createGroup(viewerUserId, "나중에 만든 모임")
                createGroup(viewerUserId, "진행 중인 모임")

                // 나중에 만든 모임을 먼저 종료해 정렬 기준이 참가 시각이 아닌 종료 시각임을 확인한다.
                val earlierEndedAt = clock.instant().minusSeconds(3600)
                endGroup(secondGroup.groupId, earlierEndedAt)
                endGroup(firstGroup.groupId, clock.instant())

                val endedGroupCards = groupCards(viewerUserId, "ENDED")
                endedGroupCards.texts("groupName") shouldBe listOf("먼저 만든 모임", "나중에 만든 모임")
                endedGroupCards.texts("endedAt") shouldBe listOf(clock.instant().toString(), earlierEndedAt.toString())
                val ongoingGroupCard = groupCards(viewerUserId).single()
                ongoingGroupCard.path("groupName").asString() shouldBe "진행 중인 모임"
                ongoingGroupCard.path("endedAt").isNull shouldBe true
            }

            test("모임을 만든 순서와 달라도 내 참여 순서로 이어 읽고 새 모임이 생겨도 중복하지 않는다") {
                val viewerId = createUser("조회 회원")
                val ownerId = createUser("모임장")
                val first = createGroup(ownerId, "먼저 만든 모임")
                val second = createGroup(ownerId, "나중에 만든 모임")
                joinGroup(second.groupId, viewerId)
                val lastJoinedId = joinGroup(first.groupId, viewerId)

                val firstPage = data(requestGroups(viewerId, size = "1"))
                firstPage.path("groups").texts("groupId") shouldBe listOf(first.groupId)
                firstPage.path("nextCursor").asString() shouldBe lastJoinedId

                createGroup(viewerId, "페이지 사이에 만든 모임")
                val lastPage = data(requestGroups(viewerId, cursor = lastJoinedId, size = "1"))
                lastPage.path("groups").texts("groupId") shouldBe listOf(second.groupId)
                lastPage.path("nextCursor").isNull shouldBe true
                countStatements { requestGroups(viewerId, cursor = lastJoinedId) } shouldBe 4L
            }

            test("종료 시각이 같은 모임은 최근 참여순으로 두고 그다음에 더 일찍 종료된 모임을 읽는다") {
                val viewerId = createUser("조회 회원")
                val first = createGroup(viewerId, "첫 모임")
                val second = createGroup(viewerId, "두 번째 모임")
                val earlier = createGroup(viewerId, "먼저 종료된 모임")
                val endedAt = Instant.parse("2026-12-12T02:30:00.123456Z")
                endGroup(first.groupId, endedAt)
                endGroup(second.groupId, endedAt)
                endGroup(earlier.groupId, endedAt.minusNanos(1_000))

                val firstPage = data(requestGroups(viewerId, "ENDED", size = "1"))
                firstPage.path("groups").texts("groupId") shouldBe listOf(second.groupId)
                val cursor = firstPage.path("nextCursor").asString()
                cursor shouldBe second.ownerGroupMemberId

                val lastPage = data(requestGroups(viewerId, "ENDED", cursor, "2"))
                lastPage.path("groups").texts("groupId") shouldBe listOf(first.groupId, earlier.groupId)
                lastPage.path("nextCursor").isNull shouldBe true
                countStatements { requestGroups(viewerId, "ENDED", cursor) } shouldBe 3L
            }

            test("기본 크기는 20개이고 나머지 한 건을 읽으면 다음 커서는 없다") {
                val viewerId = createUser("조회 회원")
                val groups = List(21) { createGroup(viewerId) }.reversed()

                val firstPage = data(requestGroups(viewerId))
                firstPage.path("groups").texts("groupId") shouldBe groups.take(20).map { it.groupId }
                val cursor = firstPage.path("nextCursor").asString()
                cursor shouldBe groups[19].ownerGroupMemberId

                val lastPage = data(requestGroups(viewerId, cursor = cursor))
                lastPage.path("groups").texts("groupId") shouldBe listOf(groups.last().groupId)
                lastPage.path("nextCursor").isNull shouldBe true
            }

            test("진행 중 목록을 넘기는 사이 마지막으로 본 모임이 종료돼도 다음 모임부터 이어 읽는다") {
                val viewerId = createUser("조회 회원")
                val earlierGroup = createGroup(viewerId, "먼저 만든 모임")
                val lastSeenGroup = createGroup(viewerId, "마지막으로 본 모임")
                endGroup(lastSeenGroup.groupId, clock.instant())

                val nextPage = data(requestGroups(viewerId, cursor = lastSeenGroup.ownerGroupMemberId))
                nextPage.path("groups").texts("groupId") shouldBe listOf(earlierGroup.groupId)
            }

            test("종료된 목록에서 진행 중인 모임의 참여나 없는 참여를 커서로 보내면 빈 페이지를 반환한다") {
                val viewerId = createUser("조회 회원")
                val ongoingGroup = createGroup(viewerId, "진행 중인 모임")
                endGroup(createGroup(viewerId, "종료된 모임").groupId, clock.instant())

                for (cursor in listOf(ongoingGroup.ownerGroupMemberId, "0000000000000")) {
                    val page = data(requestGroups(viewerId, "ENDED", cursor))
                    page.path("groups").isEmpty shouldBe true
                    page.path("nextCursor").isNull shouldBe true
                }
            }

            test("길이가 잘못된 커서와 1부터 100 사이가 아닌 크기는 400으로 거절한다") {
                val viewerId = createUser("조회 회원")

                assertError(requestGroups(viewerId, cursor = "short"), ErrorCode.INVALID_INPUT)
                for (size in listOf("0", "101", "NaN")) {
                    assertError(requestGroups(viewerId, size = size), ErrorCode.INVALID_INPUT)
                }
                requestGroups(viewerId, size = "100").status shouldBe 200
            }

            test("모임 카드에 모임장 닉네임과 모임장을 포함한 현재 인원을 담는다") {
                val ownerUserId = createUser("성실한 모임장")
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(ownerUserId, "아침 운동 모임")
                joinGroup(group.groupId, viewerUserId)
                joinGroup(group.groupId, createUser("함께하는 친구"))

                val groupCard = groupCards(viewerUserId).single()
                groupCard.properties().map { it.key }.toSet() shouldBe setOf(
                    "groupId",
                    "groupName",
                    "ownerNickname",
                    "currentMemberCount",
                    "averageAchievementRate",
                    "myPromiseCount",
                    "myOngoingPromiseCount",
                    "endedAt",
                )
                groupCard.path("groupId").asString() shouldBe group.groupId
                groupCard.path("groupName").asString() shouldBe "아침 운동 모임"
                groupCard.path("ownerNickname").asString() shouldBe "성실한 모임장"
                groupCard.path("currentMemberCount").asLong() shouldBe 3L
                groupCard.path("averageAchievementRate").asInt() shouldBe 0
                groupCard.path("myPromiseCount").isInt shouldBe true
                groupCard.path("myPromiseCount").asInt() shouldBe 0
                groupCard.path("myOngoingPromiseCount").isInt shouldBe true
                groupCard.path("myOngoingPromiseCount").asInt() shouldBe 0
                groupCard.path("endedAt").isNull shouldBe true
                groupCards(ownerUserId).single() shouldBe groupCard
            }

            test("모임 평균 달성률은 공약별 달성률의 평균을 반올림하고 공약이 없는 모임은 0이다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId, "공약이 있는 모임")
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                createGroup(viewerUserId, "공약이 없는 모임")

                // 4일 동안 매일 1회가 목표인 공약에 1회 인증해 25%다.
                createVerification(createPromise(group.ownerGroupMemberId, "책 읽기", endsOn = today.plusDays(3)))

                // 3회가 목표인 공약에 오늘 4회 인증해도 하루 목표 1회까지만 넣어 33%다. 두 공약의 평균 (25 + 33) / 2를 반올림한다.
                val friendPromiseId = createPromise(friendGroupMemberId, "아침 달리기", endsOn = today.plusDays(2))
                repeat(4) { createVerification(friendPromiseId) }

                val groupCards = groupCards(viewerUserId)
                groupCards.texts("groupName") shouldBe listOf("공약이 없는 모임", "공약이 있는 모임")
                groupCards.numbers("averageAchievementRate") shouldBe listOf(0, 29)
            }

            test("내 공약 수는 지금 참여한 모임에서 내가 만든 공약만 세고 친구 공약과 삭제한 공약은 세지 않는다") {
                val viewerUserId = createUser("조회 회원")
                val ownerUserId = createUser("다른 모임장")
                val myGroup = createGroup(viewerUserId, "내 공약 모임")
                val friendGroupMemberId = joinGroup(myGroup.groupId, createUser("함께하는 친구"))
                createPromise(myGroup.ownerGroupMemberId, "책 읽기")
                createPromise(myGroup.ownerGroupMemberId, "물 마시기")
                softDelete(Promise::class.java, createPromise(myGroup.ownerGroupMemberId, "삭제한 공약"))
                repeat(3) { createPromise(friendGroupMemberId, "아침 달리기 $it") }

                // 친구 공약만 있는 모임은 내 공약 수가 0이다.
                val friendGroup = createGroup(ownerUserId, "친구 공약 모임")
                joinGroup(friendGroup.groupId, viewerUserId)
                val friendPromiseId = createPromise(friendGroup.ownerGroupMemberId, "모임장 공약", endsOn = today.plusDays(2))
                repeat(2) { createVerification(friendPromiseId) }

                // 나간 모임은 내 공약이 남아 있어도 목록에 나오지 않는다.
                val leftGroup = createGroup(ownerUserId, "나간 모임")
                val leftGroupMemberId = joinGroup(leftGroup.groupId, viewerUserId)
                createPromise(leftGroupMemberId, "나가기 전 공약")
                softDelete(GroupMember::class.java, leftGroupMemberId)

                val groupCards = groupCards(viewerUserId)
                groupCards.texts("groupName") shouldBe listOf("친구 공약 모임", "내 공약 모임")
                // 친구 공약은 내 개수에서만 빠진다. 모임 평균에는 하루 목표를 적용한 1/3이 반영된다.
                groupCards.numbers("averageAchievementRate") shouldBe listOf(33, 0)
                groupCards.numbers("myPromiseCount") shouldBe listOf(0, 2)
                groupCards.numbers("myOngoingPromiseCount") shouldBe listOf(0, 2)
            }

            test("현재 페이지 모임의 공약만 조회하고 내 공약 수를 위해 SQL을 추가하지 않는다") {
                val viewerId = createUser("조회 회원")
                val earlierGroup = createGroup(viewerId, "공약이 있는 모임")
                createPromise(earlierGroup.ownerGroupMemberId, "책 읽기")
                val latestGroup = createGroup(viewerId, "공약이 없는 모임")

                // 다음 페이지를 확인하려고 한 건 더 읽은 모임의 공약은 이번 페이지에서 집계하지 않는다.
                val firstPage = data(requestGroups(viewerId, size = "1"))
                val cursor = firstPage.path("nextCursor").asString()
                cursor shouldBe latestGroup.ownerGroupMemberId
                firstPage.path("groups").single().path("myPromiseCount").asInt() shouldBe 0
                countStatements { requestGroups(viewerId, size = "1") } shouldBe 4L

                // 공약이 있는 페이지에서만 모임 평균을 계산할 날짜별 인증 횟수 조회가 한 번 늘어난다.
                val lastPage = data(requestGroups(viewerId, cursor = cursor, size = "1"))
                val groupCard = lastPage.path("groups").single()
                groupCard.path("myPromiseCount").asInt() shouldBe 1
                groupCard.path("myOngoingPromiseCount").asInt() shouldBe 1
                lastPage.path("ongoingGroupCount").asLong() shouldBe 2L
                lastPage.path("nextCursor").isNull shouldBe true
                countStatements { requestGroups(viewerId, cursor = cursor, size = "1") } shouldBe 5L
            }

            test("진행 중인 내 공약 수는 기간이 끝난 공약만 빼고 오늘 끝나는 공약과 시작 전 공약은 센다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId, "공약 모임")

                // 시간대가 없는 회원의 오늘은 서울 기준 12월 12일이다. 어제 끝난 공약만 진행 중인 공약에서 빠진다.
                createPromise(group.ownerGroupMemberId, "어제 끝난 공약", startsOn = today.minusDays(6), endsOn = today.minusDays(1))
                createPromise(group.ownerGroupMemberId, "오늘 끝나는 공약", startsOn = today.minusDays(2), endsOn = today)
                createPromise(group.ownerGroupMemberId, "진행 중인 공약")
                createPromise(group.ownerGroupMemberId, "내일 시작하는 공약", startsOn = today.plusDays(1))

                val groupCard = groupCards(viewerUserId).single()
                groupCard.path("myPromiseCount").asInt() shouldBe 4
                groupCard.path("myOngoingPromiseCount").asInt() shouldBe 3
            }

            test("진행 중인 내 공약 수는 요청한 회원 시간대의 자정에 기간이 끝난 공약을 뺀다") {
                // 서울의 12월 12일 자정은 UTC로 12월 11일 15:00이고, 이때 로스앤젤레스는 아직 12월 11일 07:00이다.
                val seoulMidnight = Instant.parse("2026-12-11T15:00:00Z")
                clock.reset(seoulMidnight.minusSeconds(1))
                val easternUserId = createUser("동쪽 회원")
                val westernUserId = createUser("서쪽 회원", ZoneId.of("America/Los_Angeles"))
                val group = createGroup(easternUserId)
                val westernGroupMemberId = joinGroup(group.groupId, westernUserId)
                val endsOn = LocalDate.of(2026, 12, 11)
                createPromise(group.ownerGroupMemberId, "책 읽기", startsOn = endsOn.minusDays(2), endsOn = endsOn)
                createPromise(westernGroupMemberId, "아침 달리기", startsOn = endsOn.minusDays(2), endsOn = endsOn)

                // 서울 자정 1초 전에는 종료일 당일이라 진행 중으로 센다.
                groupCards(easternUserId).single().path("myOngoingPromiseCount").asInt() shouldBe 1

                clock.reset(seoulMidnight)
                val easternGroupCard = groupCards(easternUserId).single()
                easternGroupCard.path("myPromiseCount").asInt() shouldBe 1
                easternGroupCard.path("myOngoingPromiseCount").asInt() shouldBe 0

                // 같은 시각에도 로스앤젤레스 회원에게는 아직 종료일 당일이다.
                val westernGroupCard = groupCards(westernUserId).single()
                westernGroupCard.path("myPromiseCount").asInt() shouldBe 1
                westernGroupCard.path("myOngoingPromiseCount").asInt() shouldBe 1
            }

            test("참여 중인 모임이 없으면 빈 목록을 반환한다") {
                val viewerUserId = createUser("조회 회원")
                createGroup(createUser("다른 모임장"), "참여하지 않은 모임")

                groupCards(viewerUserId).isEmpty shouldBe true
                groupCards(viewerUserId, "ENDED").isEmpty shouldBe true
            }

            test("어느 탭의 어느 페이지를 조회해도 두 탭의 전체 모임 수를 함께 반환한다") {
                val viewerUserId = createUser("조회 회원")
                val ownerUserId = createUser("다른 모임장")
                val emptyPage = data(requestGroups(viewerUserId))
                emptyPage.path("ongoingGroupCount").asLong() shouldBe 0L
                emptyPage.path("endedGroupCount").asLong() shouldBe 0L

                // 내가 만든 모임과 참가한 모임을 모두 세고, 참가자가 여럿이어도 모임은 한 번만 센다.
                repeat(2) { createGroup(viewerUserId, "내가 만든 모임 $it") }
                joinGroup(createGroup(ownerUserId, "참가한 모임").groupId, viewerUserId)
                endGroup(createGroup(viewerUserId, "종료된 모임").groupId, clock.instant())

                // 참여하지 않은 모임, 나간 모임, 삭제된 모임은 세지 않는다.
                createGroup(ownerUserId, "참여하지 않은 모임")
                softDelete(GroupMember::class.java, joinGroup(createGroup(ownerUserId, "나간 모임").groupId, viewerUserId))
                val deletedGroup = createGroup(ownerUserId, "삭제된 모임")
                joinGroup(deletedGroup.groupId, viewerUserId)
                softDelete(Group::class.java, deletedGroup.groupId)

                val firstPage = data(requestGroups(viewerUserId, size = "2"))
                firstPage.path("groups").size() shouldBe 2
                val lastPage = data(requestGroups(viewerUserId, cursor = firstPage.path("nextCursor").asString(), size = "2"))
                lastPage.path("groups").size() shouldBe 1
                val endedPage = data(requestGroups(viewerUserId, "ENDED"))

                for (page in listOf(firstPage, lastPage, endedPage)) {
                    page.path("ongoingGroupCount").asLong() shouldBe 3L
                    page.path("endedGroupCount").asLong() shouldBe 1L
                }
            }

            test("나간 모임과 삭제된 모임은 진행 중인 목록과 종료된 목록 어디에도 없다") {
                val viewerUserId = createUser("조회 회원")
                val ownerUserId = createUser("다른 모임장")
                val leftGroup = createGroup(ownerUserId, "나간 모임")
                softDelete(GroupMember::class.java, joinGroup(leftGroup.groupId, viewerUserId))
                val deletedGroup = createGroup(ownerUserId, "삭제된 모임")
                joinGroup(deletedGroup.groupId, viewerUserId)
                softDelete(Group::class.java, deletedGroup.groupId)
                val leftEndedGroup = createGroup(ownerUserId, "나간 종료 모임")
                softDelete(GroupMember::class.java, joinGroup(leftEndedGroup.groupId, viewerUserId))
                endGroup(leftEndedGroup.groupId, clock.instant())
                joinGroup(createGroup(ownerUserId, "참여 중인 모임").groupId, viewerUserId)

                groupCards(viewerUserId).texts("groupName") shouldBe listOf("참여 중인 모임")
                groupCards(viewerUserId, "ENDED").isEmpty shouldBe true
            }

            test("모임장 참여가 남아 있지 않은 모임도 목록과 상세에 남기고 모임장 닉네임만 비운다") {
                val ownerUserId = createUser("떠난 모임장")
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(ownerUserId, "종료된 모임")
                joinGroup(group.groupId, viewerUserId)
                endGroup(group.groupId, clock.instant())
                softDelete(GroupMember::class.java, group.ownerGroupMemberId)

                val groupCard = groupCards(viewerUserId, "ENDED").single()
                groupCard.path("groupId").asString() shouldBe group.groupId
                groupCard.has("ownerNickname") shouldBe true
                groupCard.path("ownerNickname").isNull shouldBe true
                groupCard.path("currentMemberCount").asLong() shouldBe 1L
                groupDetail(viewerUserId, group.groupId).path("members").texts("memberNickname") shouldBe listOf("조회 회원")
                groupDetail(viewerUserId, group.groupId).path("ownerNickname").isNull shouldBe true
            }

            test("종료 모임 목록은 공약과 인증을 읽지 않고 달성률과 내 공약 수를 null로 준다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId, "종료된 모임")
                createVerification(createPromise(group.ownerGroupMemberId, "책 읽기"))
                endGroup(group.groupId, clock.instant())

                // 회원 확인과 모임 요약, 탭별 모임 수만 읽는다.
                countStatements { requestGroups(viewerUserId, "ENDED") } shouldBe 3L

                val groupCard = groupCards(viewerUserId, "ENDED").single()
                groupCard.has("averageAchievementRate") shouldBe true
                groupCard.path("averageAchievementRate").isNull shouldBe true

                // 공약을 읽지 않았으므로 내 공약이 있어도 0개로 보이지 않게 비운다.
                for (fieldName in listOf("myPromiseCount", "myOngoingPromiseCount")) {
                    groupCard.has(fieldName) shouldBe true
                    groupCard.path(fieldName).isNull shouldBe true
                }
            }

            test("status는 대소문자를 구분하지 않고 빈 값이나 없는 상태면 400으로 응답한다") {
                val viewerUserId = createUser("조회 회원")

                requestGroups(viewerUserId, "ended").status shouldBe 200
                for (status in listOf("UNKNOWN", "")) {
                    assertError(requestGroups(viewerUserId, status), ErrorCode.INVALID_INPUT)
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                for (response in listOf(requestGroups(null), requestGroups("0000000000000"))) {
                    assertError(response, ErrorCode.UNAUTHORIZED)
                }
            }

            test("모임과 공약, 인증이 늘어도 목록을 읽는 쿼리 수는 같다") {
                val viewerUserId = createUser("조회 회원")
                val firstGroup = createGroup(viewerUserId, "처음 모임")
                createVerification(createPromise(firstGroup.ownerGroupMemberId, "책 읽기"))
                val statementCount = countStatements { requestGroups(viewerUserId) }

                repeat(3) { groupIndex ->
                    val group = createGroup(viewerUserId, "추가 모임 $groupIndex")
                    val friendGroupMemberId = joinGroup(group.groupId, createUser("친구 $groupIndex"))
                    repeat(3) { promiseIndex ->
                        val promiseId = createPromise(friendGroupMemberId, "공약 $promiseIndex")
                        repeat(2) { createVerification(promiseId) }
                    }
                }

                // 회원 확인, 모임 요약, 탭별 모임 수, 공약, 달성률 상한에 쓰는 날짜별 인증 수를 각각 한 번씩 읽는다.
                statementCount shouldBe 5L
                countStatements { requestGroups(viewerUserId) } shouldBe statementCount
                groupCards(viewerUserId).size() shouldBe 4
            }
        }

        context("GET /api/v1/groups/{groupId}") {
            test("모임 정보와 내 역할, 내 참여 ID, 현재 초대 코드를 반환한다") {
                val ownerUserId = createUser("성실한 모임장")
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(ownerUserId, "아침 운동 모임")
                val viewerGroupMemberId = joinGroup(group.groupId, viewerUserId)

                val detail = groupDetail(viewerUserId, group.groupId)
                detail.properties().map { it.key }.toSet() shouldBe setOf(
                    "groupId",
                    "groupName",
                    "ownerNickname",
                    "maxMemberCount",
                    "currentMemberCount",
                    "averageAchievementRate",
                    "endedAt",
                    "myRole",
                    "myGroupMemberId",
                    "members",
                )
                detail.path("groupId").asString() shouldBe group.groupId
                detail.path("groupName").asString() shouldBe "아침 운동 모임"
                detail.has("inviteCode") shouldBe false
                detail.path("maxMemberCount").asInt() shouldBe 10
                detail.path("currentMemberCount").asLong() shouldBe 2L
                detail.path("ownerNickname").asString() shouldBe "성실한 모임장"
                detail.path("averageAchievementRate").asInt() shouldBe 0
                detail.path("endedAt").isNull shouldBe true
                detail.path("myRole").asString() shouldBe "MEMBER"
                detail.path("myGroupMemberId").asString() shouldBe viewerGroupMemberId

                val ownerDetail = groupDetail(ownerUserId, group.groupId)
                ownerDetail.path("myRole").asString() shouldBe "OWNER"
                ownerDetail.path("myGroupMemberId").asString() shouldBe group.ownerGroupMemberId
            }

            test("멤버는 모임장을 맨 앞에 두고 나머지는 참여한 순서로 반환한다") {
                val group = createGroup(createUser("하늘 모임장"))
                val firstGroupMemberId = joinGroup(group.groupId, createUser("다람쥐"))
                val secondGroupMemberId = joinGroup(group.groupId, createUser("가을"))

                // 모임장이 참여 순서와 무관하게 맨 앞인지 보려고 두 번째 참여자를 모임장으로 바꾼다.
                database.update("update group_members set role = 'MEMBER' where id = ?", group.ownerGroupMemberId)
                database.update("update group_members set role = 'OWNER' where id = ?", secondGroupMemberId)

                val members = groupDetail(createUserInGroup(group.groupId, "조회 회원"), group.groupId).path("members")
                members.first().properties().map { it.key }.toSet() shouldBe setOf("groupMemberId", "memberNickname", "memberRole")
                members.texts("memberNickname") shouldBe listOf("가을", "하늘 모임장", "다람쥐", "조회 회원")
                members.texts("memberRole") shouldBe listOf("OWNER", "MEMBER", "MEMBER", "MEMBER")
                members.texts("groupMemberId").take(3) shouldBe listOf(secondGroupMemberId, group.ownerGroupMemberId, firstGroupMemberId)
            }

            test("목록의 공약 개수는 조회한 회원 기준으로 내 공약과 친구 공약을 따로 센다") {
                val viewerUserId = createUser("조회 회원")
                val friendUserId = createUser("함께하는 친구")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, friendUserId)
                createPromise(group.ownerGroupMemberId, "책 읽기")
                repeat(2) { createPromise(friendGroupMemberId, "아침 달리기 $it") }

                promiseCount(viewerUserId, group.groupId, "me") shouldBe 1
                promiseCount(viewerUserId, group.groupId, "friends") shouldBe 2

                // 같은 모임을 친구가 조회하면 두 개수가 서로 바뀐다.
                promiseCount(friendUserId, group.groupId, "me") shouldBe 2
                promiseCount(friendUserId, group.groupId, "friends") shouldBe 1
            }

            test("모임 평균 달성률과 현재 인원은 목록의 모임 카드와 같은 값이다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                createVerification(createPromise(group.ownerGroupMemberId, "책 읽기", endsOn = today.plusDays(3)))
                val friendPromiseId = createPromise(friendGroupMemberId, "아침 달리기", endsOn = today.plusDays(2))
                repeat(4) { createVerification(friendPromiseId) }

                // 같은 날 4회 인증한 공약은 하루 목표 1회까지만 넣어 33%이고, 25%인 공약과 평균하면 29%다.
                val detail = groupDetail(viewerUserId, group.groupId)
                val groupCard = groupCards(viewerUserId).single()
                detail.path("averageAchievementRate").asInt() shouldBe 29
                groupCard.path("averageAchievementRate").asInt() shouldBe 29
                detail.path("currentMemberCount").asLong() shouldBe 2L
                groupCard.path("currentMemberCount").asLong() shouldBe 2L
                detail.path("members").size() shouldBe 2
            }

            test("삭제한 공약과 인증, 모임을 나간 멤버의 기록은 목록과 상세에서 모두 제외한다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                val leftGroupMemberId = joinGroup(group.groupId, createUser("나간 멤버"))

                // 어제부터 4일 동안 매일 1회가 목표인 내 공약에는 오늘 인증 2건만 남긴다. 같은 날 인증이라 하루 목표 1회까지만 넣어 25%다.
                // 오늘과 어제 인증을 하나씩 삭제한다. 어제 인증이 남아 있다면 50%가 된다.
                val myStartsOn = today.minusDays(1)
                val myEndsOn = today.plusDays(2)
                val myPromiseId = createPromise(group.ownerGroupMemberId, "책 읽기", 7, 1, myStartsOn, myEndsOn)
                val verificationIds = listOf(createVerification(myPromiseId), createVerification(myPromiseId))
                softDelete(Verification::class.java, createVerification(myPromiseId))
                val yesterdayNoon = clock.instant().minus(Duration.ofDays(1))
                softDelete(Verification::class.java, createVerification(myPromiseId, yesterdayNoon))

                // 삭제한 공약과 나간 멤버의 공약은 인증이 있어도 화면과 평균에서 빠져야 한다.
                val deletedPromiseId = createPromise(friendGroupMemberId, "삭제한 공약", endsOn = today.plusDays(2))
                repeat(3) { createVerification(deletedPromiseId) }
                softDelete(Promise::class.java, deletedPromiseId)
                val leftMemberPromiseId = createPromise(leftGroupMemberId, "나간 멤버 공약", endsOn = today.plusDays(2))
                repeat(3) { createVerification(leftMemberPromiseId) }
                softDelete(GroupMember::class.java, leftGroupMemberId)

                val detail = groupDetail(viewerUserId, group.groupId)
                detail.path("currentMemberCount").asLong() shouldBe 2L
                detail.path("members").texts("memberNickname") shouldBe listOf("조회 회원", "함께하는 친구")
                promiseCount(viewerUserId, group.groupId, "me") shouldBe 1
                promiseCount(viewerUserId, group.groupId, "friends") shouldBe 0
                val myPromises = myPromises(viewerUserId, group.groupId)
                myPromises.texts("promiseTitle") shouldBe listOf("책 읽기")
                myPromises.single().path("achievementRate").asInt() shouldBe 25
                friendPromises(viewerUserId, group.groupId).isEmpty shouldBe true
                detail.path("averageAchievementRate").asInt() shouldBe 25
                todayVerifications(viewerUserId, group.groupId).texts("verificationId") shouldBe verificationIds.reversed()
                val groupCard = groupCards(viewerUserId).single()
                groupCard.path("currentMemberCount").asLong() shouldBe 2L
                groupCard.path("averageAchievementRate").asInt() shouldBe 25
            }

            test("종료된 모임도 현재 참여자는 기록을 조회할 수 있고 달성률과 초대 코드는 받지 않는다") {
                val viewerUserId = createUser("조회 회원")
                val ownerUserId = createUser("성실한 모임장")
                val group = createGroup(ownerUserId)
                val viewerGroupMemberId = joinGroup(group.groupId, viewerUserId)
                val verificationId = createVerification(createPromise(viewerGroupMemberId, "책 읽기", endsOn = today.plusDays(3)))
                endGroup(group.groupId, clock.instant())

                val detail = groupDetail(viewerUserId, group.groupId)
                detail.path("endedAt").asString() shouldBe clock.instant().toString()
                detail.has("inviteCode") shouldBe false
                detail.path("members").texts("memberNickname") shouldBe listOf("성실한 모임장", "조회 회원")
                detail.path("averageAchievementRate").isNull shouldBe true
                for (card in listOf(myPromises(viewerUserId, group.groupId).single(), friendPromises(ownerUserId, group.groupId).single())) {
                    card.path("promiseTitle").asString() shouldBe "책 읽기"
                    // 모임은 종료됐어도 공약의 종료일은 아직 지나지 않았다.
                    card.path("isEnded").asBoolean() shouldBe false
                    card.path("achievementRate").isNull shouldBe true
                }
                // 회원과 모임, 공약만 읽고 인증은 조회하지 않는다.
                countStatements { requestReadEndpoint(viewerUserId, "/api/v1/groups/${group.groupId}/promises/me") } shouldBe 3L
                countStatements { requestReadEndpoint(ownerUserId, "/api/v1/groups/${group.groupId}/promises/friends") } shouldBe 3L
                todayVerifications(viewerUserId, group.groupId).texts("verificationId") shouldBe listOf(verificationId)
            }

            test("모임 밖 회원과 나간 회원, 없는 모임과 삭제된 모임은 모두 같은 404로 응답한다") {
                val ownerUserId = createUser("성실한 모임장")
                val outsiderUserId = createUser("모임 밖 회원")
                val leftUserId = createUser("나간 회원")
                val group = createGroup(ownerUserId)
                softDelete(GroupMember::class.java, joinGroup(group.groupId, leftUserId))
                val deletedGroup = createGroup(ownerUserId, "삭제된 모임")
                softDelete(Group::class.java, deletedGroup.groupId)

                // ID의 형식은 따로 검증하지 않고 일치하는 모임이 없는 경우와 같은 오류로 응답한다.
                val responses = listOf(
                    requestGroupDetail(outsiderUserId, group.groupId),
                    requestGroupDetail(leftUserId, group.groupId),
                    requestGroupDetail(ownerUserId, "0000000000000"),
                    requestGroupDetail(ownerUserId, "not-a-group-id"),
                    requestGroupDetail(ownerUserId, deletedGroup.groupId),
                )
                for (response in responses) {
                    assertError(response, ErrorCode.GROUP_NOT_FOUND)
                }
                requestGroupDetail(ownerUserId, group.groupId).status shouldBe 200
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                val group = createGroup(createUser("성실한 모임장"))

                for (response in listOf(requestGroupDetail(null, group.groupId), requestGroupDetail("0000000000000", group.groupId))) {
                    assertError(response, ErrorCode.UNAUTHORIZED)
                }
            }

            test("멤버와 공약, 인증이 늘어도 상세와 친구 공약 목록을 읽는 쿼리 수는 같다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                createVerification(createPromise(group.ownerGroupMemberId, "책 읽기"))

                // 공약이 없으면 날짜별 인증 수를 읽지 않으므로, 처음 잴 때도 친구 공약을 하나 둔다.
                val firstFriendGroupMemberId = joinGroup(group.groupId, createUser("처음 친구"))
                createVerification(createPromise(firstFriendGroupMemberId, "처음 공약"))
                val path = "/api/v1/groups/${group.groupId}/promises/friends"
                val detailStatementCount = countStatements { requestGroupDetail(viewerUserId, group.groupId) }
                val friendStatementCount = countStatements { requestReadEndpoint(viewerUserId, path) }

                repeat(4) { memberIndex ->
                    val friendGroupMemberId = joinGroup(group.groupId, createUser("친구 $memberIndex"))
                    repeat(3) { promiseIndex ->
                        val promiseId = createPromise(friendGroupMemberId, "공약 $promiseIndex")
                        repeat(2) { createVerification(promiseId) }
                    }
                }

                // 상세는 회원, 모임 요약, 멤버, 공약 달성률을, 친구 공약 목록은 회원, 참여 확인, 공약을 한 번씩 읽는다.
                // 둘 다 달성률 상한에 쓰는 날짜별 인증 수를 한 번 더 읽는다.
                detailStatementCount shouldBe 5L
                friendStatementCount shouldBe 4L
                countStatements { requestGroupDetail(viewerUserId, group.groupId) } shouldBe detailStatementCount
                countStatements { requestReadEndpoint(viewerUserId, path) } shouldBe friendStatementCount
                friendPromises(viewerUserId, group.groupId).size() shouldBe 13
            }
        }

        context("GET /api/v1/groups/{groupId}/promises/me") {
            test("내 공약만 최신 생성순으로 반환하고 친구 공약과 삭제한 공약은 제외한다") {
                val ownerUserId = createUser("모임장")
                val group = createGroup(ownerUserId)
                val friendUserId = createUser("친구")
                val friendGroupMemberId = joinGroup(group.groupId, friendUserId)
                val firstPromiseId = createPromise(group.ownerGroupMemberId, "아침 달리기")
                val secondPromiseId = createPromise(group.ownerGroupMemberId, "저녁 독서")
                val deletedPromiseId = createPromise(group.ownerGroupMemberId, "지운 공약")
                createPromise(friendGroupMemberId, "친구 공약")
                softDelete(Promise::class.java, deletedPromiseId)

                val response = requestReadEndpoint(ownerUserId, "/api/v1/groups/${group.groupId}/promises/me")

                response.status shouldBe 200
                val promises = data(response).path("promises")
                promises.texts("promiseId") shouldBe listOf(secondPromiseId, firstPromiseId)
                promises.first().properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "promiseTitle", "authorNickname", "weeklyTargetDays", "dailyTargetCount", "startsOn", "endsOn", "achievementRate", "isEnded",
                )
            }

            test("종료된 모임도 조회하며 공약이 없으면 빈 목록을 반환한다") {
                val ownerUserId = createUser("모임장")
                val group = createGroup(ownerUserId)
                endGroup(group.groupId, clock.instant())

                val response = requestReadEndpoint(ownerUserId, "/api/v1/groups/${group.groupId}/promises/me")

                response.status shouldBe 200
                data(response).path("promises").isEmpty shouldBe true
            }

            test("로그인하지 않았거나 없는 회원, 참여하지 않은 모임의 요청은 거절한다") {
                val group = createGroup(createUser("모임장"))
                val path = "/api/v1/groups/${group.groupId}/promises/me"

                requestReadEndpoint(null, path).status shouldBe 401
                assertError(requestReadEndpoint("0000000000000", path), ErrorCode.UNAUTHORIZED)
                assertError(requestReadEndpoint(createUser("외부 회원"), path), ErrorCode.GROUP_NOT_FOUND)
                assertError(requestReadEndpoint(createUser("다른 회원"), "/api/v1/groups/0000000000000/promises/me"), ErrorCode.GROUP_NOT_FOUND)
            }

            test("공약 카드에 목표와 기간, 달성률을 담고 주간 공약의 마지막 주는 포함된 날만큼만 목표로 센다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))

                // 월요일에 시작해 다음 주 화요일에 끝나는 주 3일, 하루 2회 공약이다.
                // 첫 주는 3일, 이틀만 포함된 마지막 주는 2일을 세어 목표는 (3 + 2) × 2 = 10회다.
                val startsOn = LocalDate.of(2026, 12, 7)
                val weeklyPromiseId = createPromise(group.ownerGroupMemberId, "주간 운동", 3, 2, startsOn, startsOn.plusDays(8))

                // 월요일과 화요일에 하루 목표인 2회씩 인증해 4회를 넣는다.
                val mondayNoon = Instant.parse("2026-12-07T03:00:00Z")
                val tuesdayNoon = mondayNoon.plus(Duration.ofDays(1))
                repeat(2) { createVerification(weeklyPromiseId, mondayNoon) }
                repeat(2) { createVerification(weeklyPromiseId, tuesdayNoon) }

                // 3회가 목표인 친구 공약에 오늘 4회 인증해도 하루 목표 1회만 넣어 1 / 3로 33%이고, 인증이 없는 공약은 0이다.
                val sameDayEndsOn = today.plusDays(2)
                val sameDayPromiseId = createPromise(friendGroupMemberId, "아침 달리기", 7, 1, today, sameDayEndsOn)
                repeat(4) { createVerification(sameDayPromiseId) }
                createPromise(friendGroupMemberId, "일기 쓰기")

                val weeklyPromiseCard = myPromises(viewerUserId, group.groupId).single()
                weeklyPromiseCard.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId",
                    "promiseTitle",
                    "authorNickname",
                    "weeklyTargetDays",
                    "dailyTargetCount",
                    "startsOn",
                    "endsOn",
                    "achievementRate",
                    "isEnded",
                )
                weeklyPromiseCard.path("promiseId").asString() shouldBe weeklyPromiseId
                weeklyPromiseCard.path("promiseTitle").asString() shouldBe "주간 운동"
                weeklyPromiseCard.path("authorNickname").asString() shouldBe "조회 회원"
                weeklyPromiseCard.path("weeklyTargetDays").asInt() shouldBe 3
                weeklyPromiseCard.path("dailyTargetCount").asInt() shouldBe 2
                weeklyPromiseCard.path("startsOn").asString() shouldBe "2026-12-07"
                weeklyPromiseCard.path("endsOn").asString() shouldBe "2026-12-15"
                weeklyPromiseCard.path("achievementRate").asInt() shouldBe 40
                val friendPromises = friendPromises(viewerUserId, group.groupId)
                friendPromises.texts("promiseTitle") shouldBe listOf("일기 쓰기", "아침 달리기")
                friendPromises.numbers("achievementRate") shouldBe listOf(0, 33)
            }

            test("주 3일 하루 2회 공약을 6일 한 번씩 인증하면 나와 친구의 카드 및 모임 평균은 50%다") {
                val ownerId = createUser("모임장")
                val viewerId = createUser("친구")
                val group = createGroup(ownerId)
                joinGroup(group.groupId, viewerId)
                val monday = LocalDate.of(2026, 12, 7)
                val promiseId = createPromise(group.ownerGroupMemberId, "매일 운동", 3, 2, monday, monday.plusDays(6))
                val mondayNoon = Instant.parse("2026-12-07T03:00:00Z")
                repeat(6) { day ->
                    createVerification(promiseId, mondayNoon.plus(Duration.ofDays(day.toLong())))
                }

                myPromises(ownerId, group.groupId).single().path("achievementRate").asInt() shouldBe 50
                friendPromises(viewerId, group.groupId).single().path("achievementRate").asInt() shouldBe 50
                groupDetail(viewerId, group.groupId).path("averageAchievementRate").asInt() shouldBe 50
                groupCards(viewerId).single().path("averageAchievementRate").asInt() shouldBe 50
            }

            test("같은 날 여러 번 인증해도 하루 목표까지만, 한 주(월~일)에는 그 주 목표까지만 달성률에 넣는다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)

                // 11월 30일 월요일부터 4주 동안 주 3일, 하루 1회가 목표라 전체 목표는 12회다.
                // 첫날 전체 목표만큼 12회 인증해도 하루 목표 1회만 넣어 1 / 12로 8%다.
                val firstDayStartsOn = LocalDate.of(2026, 11, 30)
                val firstDayNoon = Instant.parse("2026-11-30T03:00:00Z")
                val firstDayPromiseId = createPromise(group.ownerGroupMemberId, "첫날 몰아 인증", 3, 1, firstDayStartsOn)
                repeat(12) { createVerification(firstDayPromiseId, firstDayNoon) }

                // 11월 25일 수요일부터 4주 동안 주 3일, 하루 1회 공약이다. 수요일부터 5일이 걸친 첫 주와 이틀만 걸친 마지막 주를 포함해 목표는 3 + 3 + 3 + 3 + 2 = 14회다.
                // 수요일부터 일요일까지 5일과 다음 주 월요일, 화요일에 인증하면 첫 주는 주간 목표 3회만, 다음 주는 2회를 넣어 5 / 14로 36%다.
                // 시작일부터 7일씩 묶으면 3 / 14로 21%, 일요일부터 한 주로 묶으면 6 / 14로 43%가 된다.
                val midweekStartsOn = LocalDate.of(2026, 11, 25)
                val firstWednesdayNoon = Instant.parse("2026-11-25T03:00:00Z")
                val midweekPromiseId = createPromise(group.ownerGroupMemberId, "수요일 시작", 3, 1, midweekStartsOn)
                repeat(7) { day ->
                    val recordedAtUtc = firstWednesdayNoon.plus(Duration.ofDays(day.toLong()))
                    createVerification(midweekPromiseId, recordedAtUtc)
                }

                val myPromises = myPromises(viewerUserId, group.groupId)
                myPromises.texts("promiseTitle") shouldBe listOf("수요일 시작", "첫날 몰아 인증")
                myPromises.numbers("achievementRate") shouldBe listOf(36, 8)

                // 모임 평균 달성률도 상한을 적용한 공약별 달성률 36과 8의 평균 22다.
                groupDetail(viewerUserId, group.groupId).path("averageAchievementRate").asInt() shouldBe 22
                groupCards(viewerUserId).single().path("averageAchievementRate").asInt() shouldBe 22
            }

            test("하루 상한은 인증할 때 저장한 작성자 날짜로 나눈다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)

                // 12월 7일 월요일부터 4주 동안 매일 1회가 목표라 전체 목표는 28회다.
                val startsOn = LocalDate.of(2026, 12, 7)
                val promiseId = createPromise(group.ownerGroupMemberId, "자정 인증", 7, 1, startsOn)

                // 서울 시각으로 12월 11일 23:59:59와 12월 12일 00:00:00이다. UTC로는 둘 다 12월 11일이지만 작성자 날짜가 달라 이틀로 센다.
                val beforeSeoulMidnight = Instant.parse("2026-12-11T14:59:59Z")
                val atSeoulMidnight = Instant.parse("2026-12-11T15:00:00Z")
                createVerification(promiseId, beforeSeoulMidnight)
                createVerification(promiseId, atSeoulMidnight)

                // 2 / 28을 반올림해 7%다. UTC 날짜로 나누면 1 / 28로 4%가 된다.
                myPromises(viewerUserId, group.groupId).single().path("achievementRate").asInt() shouldBe 7
            }
        }

        context("GET /api/v1/groups/{groupId}/promises/friends") {
            test("친구 공약만 최신 생성순으로 반환하고 내 공약과 삭제한 공약은 제외한다") {
                val ownerUserId = createUser("모임장")
                val group = createGroup(ownerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("친구"))
                val firstPromiseId = createPromise(friendGroupMemberId, "아침 달리기")
                val secondPromiseId = createPromise(friendGroupMemberId, "저녁 독서")
                val deletedPromiseId = createPromise(friendGroupMemberId, "지운 공약")
                createPromise(group.ownerGroupMemberId, "내 공약")
                softDelete(Promise::class.java, deletedPromiseId)

                val response = requestReadEndpoint(ownerUserId, "/api/v1/groups/${group.groupId}/promises/friends")

                response.status shouldBe 200
                val promises = data(response).path("promises")
                promises.texts("promiseId") shouldBe listOf(secondPromiseId, firstPromiseId)
                promises.first().path("cheeredToday").asBoolean() shouldBe false
            }

            test("오늘 직접 응원한 공약만 cheeredToday가 true이고 다음 날에는 false다") {
                val ownerUserId = createUser("모임장")
                val group = createGroup(ownerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("친구"))
                val otherPromiseId = createPromise(friendGroupMemberId, "아침 달리기")
                val cheeredPromiseId = createPromise(friendGroupMemberId, "저녁 독서")
                val path = "/api/v1/groups/${group.groupId}/promises/friends"
                sendPromiseCheer(ownerUserId, cheeredPromiseId)

                val promises = data(requestReadEndpoint(ownerUserId, path)).path("promises")
                promises.cheeredTodayByPromiseId() shouldBe mapOf(cheeredPromiseId to true, otherPromiseId to false)

                clock.reset(Instant.parse("2026-12-13T03:00:00Z"))
                val nextDayPromises = data(requestReadEndpoint(ownerUserId, path)).path("promises")
                nextDayPromises.cheeredTodayByPromiseId() shouldBe mapOf(cheeredPromiseId to false, otherPromiseId to false)
            }

            test("친구 공약 중 내가 오늘 직접 응원한 공약만 cheeredToday가 true다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                val otherUserId = createUser("다른 친구")
                joinGroup(group.groupId, otherUserId)
                val cheeredPromiseId = createPromise(friendGroupMemberId, "책 읽기")
                val verificationCheeredPromiseId = createPromise(friendGroupMemberId, "달리기")
                val otherCheeredPromiseId = createPromise(friendGroupMemberId, "일기 쓰기")
                val verificationId = createVerification(verificationCheeredPromiseId)
                createPromise(group.ownerGroupMemberId, "내 공약")

                // 내 인증 응원과 다른 회원의 직접 응원은 내 직접 응원으로 세지 않는다.
                sendPromiseCheer(viewerUserId, cheeredPromiseId)
                transactions.executeWithoutResult {
                    val verification = entityManager.find(Verification::class.java, verificationId)
                    entityManager.persist(verificationCheerFixture(viewerUserId, verification, CheerType.GREAT_JOB, clock.instant()))
                    entityManager.persist(promiseCheerFixture(otherUserId, otherCheeredPromiseId, CheerType.CHEER_UP, clock.instant()))
                }
                val friendPromises = friendPromises(viewerUserId, group.groupId)

                friendPromises.cheeredTodayByPromiseId() shouldBe mapOf(
                    cheeredPromiseId to true,
                    verificationCheeredPromiseId to false,
                    otherCheeredPromiseId to false,
                )
            }

            test("cheeredToday는 회원 시간대의 자정 직전까지 유지되고 자정부터 false다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                val promiseId = createPromise(friendGroupMemberId, "책 읽기")
                sendPromiseCheer(viewerUserId, promiseId)

                clock.reset(Instant.parse("2026-12-12T14:59:59Z"))
                friendPromises(viewerUserId, group.groupId).cheeredTodayByPromiseId() shouldBe mapOf(promiseId to true)

                clock.reset(Instant.parse("2026-12-12T15:00:00Z"))
                friendPromises(viewerUserId, group.groupId).cheeredTodayByPromiseId() shouldBe mapOf(promiseId to false)
            }

            test("종료일이 오늘보다 앞선 공약만 isEnded가 true이고 오늘 끝나는 공약과 시작 전 공약은 false다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                val endedPromiseId = createPromise(friendGroupMemberId, "어제 끝난 공약", startsOn = today.minusDays(7), endsOn = today.minusDays(1))
                val endingTodayPromiseId = createPromise(friendGroupMemberId, "오늘 끝나는 공약", startsOn = today.minusDays(6), endsOn = today)
                val upcomingPromiseId = createPromise(friendGroupMemberId, "내일 시작하는 공약", startsOn = today.plusDays(1))

                val friendPromises = friendPromises(viewerUserId, group.groupId)

                friendPromises.texts("promiseId") shouldBe listOf(upcomingPromiseId, endingTodayPromiseId, endedPromiseId)
                friendPromises.values().map { it.path("isEnded").asBoolean() } shouldBe listOf(false, false, true)
                // 친구 탭의 공약은 공통 카드 필드에 cheeredToday만 더 붙는다.
                friendPromises.first().properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId",
                    "promiseTitle",
                    "authorNickname",
                    "weeklyTargetDays",
                    "dailyTargetCount",
                    "startsOn",
                    "endsOn",
                    "achievementRate",
                    "cheeredToday",
                    "isEnded",
                )
            }

            test("isEnded는 조회 회원이 아닌 공약 작성자 시간대의 자정에 바뀌고 작성자의 나의 공약 탭과 같다") {
                val viewerUserId = createUser("서울 회원", ZoneId.of("Asia/Seoul"))
                val group = createGroup(viewerUserId)
                val authorUserId = createUser("로스앤젤레스 친구", ZoneId.of("America/Los_Angeles"))
                val promiseId = createPromise(joinGroup(group.groupId, authorUserId), "오늘 끝나는 공약", startsOn = today.minusDays(6), endsOn = today)

                // 작성자에게는 종료일인 12월 12일 23:59:59다. 조회 회원의 서울은 이미 13일이지만 작성자는 아직 인증할 수 있다.
                clock.reset(Instant.parse("2026-12-13T07:59:59Z"))
                sendPromiseCheer(viewerUserId, promiseId)
                friendPromises(viewerUserId, group.groupId).single().path("isEnded").asBoolean() shouldBe false
                myPromises(authorUserId, group.groupId).single().path("isEnded").asBoolean() shouldBe false

                // 작성자의 13일 자정부터 두 사람 모두에게 끝난 공약이다. 응원 여부는 보낸 회원의 서울 날짜가 그대로라 바뀌지 않는다.
                clock.reset(Instant.parse("2026-12-13T08:00:00Z"))
                val friendPromise = friendPromises(viewerUserId, group.groupId).single()
                friendPromise.path("isEnded").asBoolean() shouldBe true
                friendPromise.path("cheeredToday").asBoolean() shouldBe true
                myPromises(authorUserId, group.groupId).single().path("isEnded").asBoolean() shouldBe true
            }

            test("끝난 공약은 인증을 조회하지 않고 achievementRate를 null로 내리며 모임 평균에는 그대로 포함한다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val authorUserId = createUser("함께하는 친구")
                val authorGroupMemberId = joinGroup(group.groupId, authorUserId)
                val friendsPath = "/api/v1/groups/${group.groupId}/promises/friends"
                val myPath = "/api/v1/groups/${group.groupId}/promises/me"

                // 7회가 목표인 공약에 끝나는 날 한 번 인증해 달성률은 1 / 7로 14%다.
                val endedPromiseId = createPromise(authorGroupMemberId, "어제 끝난 공약", 7, 1, today.minusDays(7), today.minusDays(1))
                createVerification(endedPromiseId, clock.instant().minus(Duration.ofDays(1)))

                // 끝난 공약만 있으면 회원, 모임, 공약 조회 세 번으로 끝난다.
                countStatements { requestReadEndpoint(viewerUserId, friendsPath) } shouldBe 3L
                countStatements { requestReadEndpoint(authorUserId, myPath) } shouldBe 3L

                // 3회가 목표인 진행 중 공약에 한 번 인증해 달성률은 1 / 3로 33%다.
                val ongoingPromiseId = createPromise(authorGroupMemberId, "진행 중인 공약", 7, 1, today, today.plusDays(2))
                createVerification(ongoingPromiseId)

                listOf(friendPromises(viewerUserId, group.groupId), myPromises(authorUserId, group.groupId)).forEach { promises ->
                    promises.texts("promiseId") shouldBe listOf(ongoingPromiseId, endedPromiseId)
                    promises.path(0).path("achievementRate").asInt() shouldBe 33
                    promises.path(1).path("achievementRate").isNull shouldBe true
                }

                // 두 탭 모두 진행 중인 공약들의 일별 인증만 한 번에 집계한다.
                countStatements { requestReadEndpoint(viewerUserId, friendsPath) } shouldBe 4L
                countStatements { requestReadEndpoint(authorUserId, myPath) } shouldBe 4L

                // 모임 평균은 14와 33의 평균 23.5를 반올림한 24다.
                groupCards(viewerUserId).single().path("averageAchievementRate").asInt() shouldBe 24
                groupDetail(viewerUserId, group.groupId).path("averageAchievementRate").asInt() shouldBe 24
            }

            test("끝난 친구 공약에도 직접 응원을 보낼 수 있고 목록에는 cheeredToday와 isEnded가 모두 true다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val friendGroupMemberId = joinGroup(group.groupId, createUser("함께하는 친구"))
                val endedPromiseId = createPromise(friendGroupMemberId, "어제 끝난 공약", startsOn = today.minusDays(7), endsOn = today.minusDays(1))

                // 끝난 공약에도 응원을 허용하는 정책이라 응원 API가 거절하지 않고 201로 저장한다.
                sendPromiseCheer(viewerUserId, endedPromiseId)
                val friendPromise = friendPromises(viewerUserId, group.groupId).single()

                friendPromise.path("cheeredToday").asBoolean() shouldBe true
                friendPromise.path("isEnded").asBoolean() shouldBe true
            }

            test("로그인하지 않았거나 없는 회원, 참여하지 않은 모임의 요청은 거절한다") {
                val group = createGroup(createUser("모임장"))
                val path = "/api/v1/groups/${group.groupId}/promises/friends"

                requestReadEndpoint(null, path).status shouldBe 401
                assertError(requestReadEndpoint("0000000000000", path), ErrorCode.UNAUTHORIZED)
                assertError(requestReadEndpoint(createUser("외부 회원"), path), ErrorCode.GROUP_NOT_FOUND)
                assertError(requestReadEndpoint(createUser("다른 회원"), "/api/v1/groups/0000000000000/promises/friends"), ErrorCode.GROUP_NOT_FOUND)
            }
        }

        context("GET /api/v1/groups/{groupId}/leave-preview") {
            test("모임 이름과 나가면 사라질 내 공약과 인증, 받은 응원과 보낸 응원 수를 반환한다") {
                val ownerUserId = createUser("모임장")
                val memberUserId = createUser("멤버")
                val group = createGroup(ownerUserId)
                val myPromiseId = createPromise(joinGroup(group.groupId, memberUserId), "책 읽기")
                val friendPromiseId = createPromise(group.ownerGroupMemberId, "아침 달리기")
                val myVerificationId = createVerification(myPromiseId)
                createVerification(myPromiseId)
                createVerification(friendPromiseId)
                sendPromiseCheer(ownerUserId, myPromiseId)
                sendPromiseCheer(memberUserId, friendPromiseId)
                transactions.executeWithoutResult {
                    val verification = entityManager.find(Verification::class.java, myVerificationId)
                    entityManager.persist(verificationCheerFixture(ownerUserId, verification, CheerType.GREAT_JOB, clock.instant()))
                }

                val preview = data(requestReadEndpoint(memberUserId, "/api/v1/groups/${group.groupId}/leave-preview"))

                preview.path("groupName").asString().isNotBlank() shouldBe true
                preview.path("promiseCount").asLong() shouldBe 1L
                preview.path("verificationCount").asLong() shouldBe 2L
                preview.path("receivedCheerCount").asLong() shouldBe 2L
                preview.path("sentCheerCount").asLong() shouldBe 1L

                // 회원, 모임, 참여, 기록 수를 한 번씩 읽는다.
                countStatements { requestReadEndpoint(memberUserId, "/api/v1/groups/${group.groupId}/leave-preview") } shouldBe 4L
            }

            test("모임장은 409, 종료된 모임은 409, 모임 밖 회원은 404다") {
                val ownerUserId = createUser("모임장")
                val memberUserId = createUser("멤버")
                val group = createGroup(ownerUserId)
                joinGroup(group.groupId, memberUserId)
                val path = "/api/v1/groups/${group.groupId}/leave-preview"

                assertError(requestReadEndpoint(ownerUserId, path), ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
                assertError(requestReadEndpoint(createUser("외부 회원"), path), ErrorCode.GROUP_NOT_FOUND)

                endGroup(group.groupId, clock.instant())
                assertError(requestReadEndpoint(memberUserId, path), ErrorCode.GROUP_ENDED)
            }
        }

        context("GET /api/v1/groups/{groupId}/invite-code") {
            test("모임장과 현재 멤버에게 현재 코드를 반환하고 교체된 코드도 새로 읽는다") {
                val ownerId = createUser("모임장")
                val memberId = createUser("멤버")
                val group = createGroup(ownerId)
                joinGroup(group.groupId, memberId)

                for (userId in listOf(ownerId, memberId)) {
                    val response = requestInviteCode(userId, group.groupId)
                    response.status shouldBe 200
                    data(response).properties().map { it.key }.toSet() shouldBe setOf("groupId", "inviteCode")
                    data(response).path("inviteCode").asString() shouldBe group.inviteCode
                }

                transactions.executeWithoutResult { entityManager.find(Group::class.java, group.groupId).replaceInviteCode("NEWCODE1") }

                data(requestInviteCode(memberId, group.groupId)).path("inviteCode").asString() shouldBe "NEWCODE1"
                countStatements { requestInviteCode(memberId, group.groupId) } shouldBe 2L
            }

            test("종료 모임은 초대할 수 없고 상세 기록은 계속 조회할 수 있다") {
                val ownerId = createUser("모임장")
                val group = createGroup(ownerId)
                endGroup(group.groupId, clock.instant())

                val response = requestInviteCode(ownerId, group.groupId)
                assertError(response, ErrorCode.GROUP_ENDED)
                groupDetail(ownerId, group.groupId).has("inviteCode") shouldBe false
            }

            test("비참여자, 나간 회원, 삭제되거나 없는 모임에는 코드를 노출하지 않는다") {
                val ownerId = createUser("모임장")
                val outsiderId = createUser("외부 회원")
                val leftUserId = createUser("나간 회원")
                val group = createGroup(ownerId)
                softDelete(GroupMember::class.java, joinGroup(group.groupId, leftUserId))
                val deletedGroup = createGroup(ownerId, "삭제 모임")
                softDelete(Group::class.java, deletedGroup.groupId)

                for ((userId, groupId) in listOf(outsiderId to group.groupId, leftUserId to group.groupId, ownerId to deletedGroup.groupId, ownerId to "unknown")) {
                    val response = requestInviteCode(userId, groupId)
                    assertError(response, ErrorCode.GROUP_NOT_FOUND)
                }
            }

            test("미인증 요청과 실제 회원이 없는 토큰은 401로 응답한다") {
                val group = createGroup(createUser("모임장"))

                for (userId in listOf(null, "0000000000000")) {
                    val response = requestInviteCode(userId, group.groupId)
                    assertError(response, ErrorCode.UNAUTHORIZED)
                }
            }
        }

        context("GET /api/v1/groups/{groupId}/verifications") {
            test("같은 시각의 인증도 커서로 중복 없이 읽고 중간에 새 인증이 추가되어도 페이지가 밀리지 않는다") {
                val ownerId = createUser("모임장")
                val group = createGroup(ownerId)
                val promiseId = createPromise(group.ownerGroupMemberId, "책 읽기")
                val verificationIds = (1..5).map { createVerification(promiseId) }.reversed()

                val firstPage = data(requestGroupVerifications(ownerId, group.groupId, size = "2"))
                firstPage.path("records").texts("verificationId") shouldBe verificationIds.take(2)
                firstPage.path("nextCursor").asString() shouldBe verificationIds[1]
                createVerification(promiseId)

                val secondPage = data(requestGroupVerifications(ownerId, group.groupId, firstPage.path("nextCursor").asString(), "2"))
                secondPage.path("records").texts("verificationId") shouldBe verificationIds.subList(2, 4)
                val lastPage = data(requestGroupVerifications(ownerId, group.groupId, secondPage.path("nextCursor").asString(), "2"))
                lastPage.path("records").texts("verificationId") shouldBe verificationIds.drop(4)
                lastPage.path("nextCursor").isNull shouldBe true
            }

            test("size 범위와 커서 길이를 검증하고 없는 커서는 빈 페이지를 반환한다") {
                val ownerId = createUser("모임장")
                val group = createGroup(ownerId)
                createVerification(createPromise(group.ownerGroupMemberId, "책 읽기"))

                for (size in listOf("0", "101", "text")) {
                    val response = requestGroupVerifications(ownerId, group.groupId, size = size)
                    assertError(response, ErrorCode.INVALID_INPUT)
                }
                requestGroupVerifications(ownerId, group.groupId, cursor = "bad").status shouldBe 400
                data(requestGroupVerifications(ownerId, group.groupId, cursor = "0000000000000")).path("records").isEmpty shouldBe true
                data(requestGroupVerifications(ownerId, group.groupId, size = "100")).path("records").size() shouldBe 1
            }

            test("인증이 없어도 성공하며 종료된 모임도 조회한다") {
                val ownerId = createUser("모임장")
                val group = createGroup(ownerId)
                endGroup(group.groupId, clock.instant())

                val response = requestGroupVerifications(ownerId, group.groupId)
                response.status shouldBe 200
                data(response).path("records").isEmpty shouldBe true
                data(response).path("nextCursor").isNull shouldBe true
                countStatements { requestGroupVerifications(ownerId, group.groupId) } shouldBe 3L

                createVerification(createPromise(group.ownerGroupMemberId, "책 읽기"))
                countStatements { requestGroupVerifications(ownerId, group.groupId) } shouldBe 3L
            }

            test("비참여자와 없는 모임은 인증 조회 전에 거절하고 미인증 요청은 401로 응답한다") {
                val ownerId = createUser("모임장")
                val outsiderId = createUser("외부 회원")
                val group = createGroup(ownerId)

                countStatements(404) { requestGroupDetail(outsiderId, group.groupId) } shouldBe 2L
                countStatements(404) { requestGroupVerifications(outsiderId, group.groupId) } shouldBe 2L
                countStatements(404) { requestGroupVerifications(ownerId, "unknown") } shouldBe 2L
                requestGroupVerifications(null, group.groupId).status shouldBe 401
                requestGroupVerifications("0000000000000", group.groupId).status shouldBe 401
            }

            test("오늘의 인증 첫 페이지는 공통 기본 크기 20건과 다음 커서를 반환한다") {
                val viewerUserId = createUser("조회 회원")
                val group = createGroup(viewerUserId)
                val myPromiseId = createPromise(group.ownerGroupMemberId, "책 읽기")
                val friendPromiseId = createPromise(joinGroup(group.groupId, createUser("함께하는 친구")), "아침 달리기")

                // 같은 시각에 남긴 인증도 ID로 순서가 정해지고, 기본 페이지 다음을 이어 읽을 수 있다.
                val dayStartsAt = Instant.parse("2026-12-11T15:00:00Z")
                val verificationIds = (0L until 24L).map { index ->
                    val promiseId = if (index % 2 == 0L) myPromiseId else friendPromiseId
                    createVerification(promiseId, dayStartsAt.plusSeconds(60 * minOf(index, 22L)), "오늘의 실천을 기록한 ${index}번째 인증입니다.")
                }

                val firstPage = data(requestGroupVerifications(viewerUserId, group.groupId))
                val todayVerifications = firstPage.path("records")
                todayVerifications.texts("verificationId") shouldBe verificationIds.reversed().take(20)
                val latestVerification = todayVerifications.first()
                latestVerification.properties().map { it.key }.toSet() shouldBe setOf(
                    "verificationId",
                    "promiseId",
                    "promiseTitle",
                    "authorNickname",
                    "content",
                    "recordedAtUtc",
                    "authorLocalDate",
                )
                latestVerification.path("promiseId").asString() shouldBe friendPromiseId
                latestVerification.path("promiseTitle").asString() shouldBe "아침 달리기"
                latestVerification.path("authorNickname").asString() shouldBe "함께하는 친구"
                latestVerification.path("content").asString() shouldBe "오늘의 실천을 기록한 23번째 인증입니다."
                latestVerification.path("recordedAtUtc").asString() shouldBe "2026-12-11T15:22:00Z"
                todayVerifications.last().path("promiseTitle").asString() shouldBe "책 읽기"
                todayVerifications.last().path("authorNickname").asString() shouldBe "조회 회원"

                val nextCursor = firstPage.path("nextCursor").asString()
                nextCursor shouldBe verificationIds.reversed()[19]
                val remainingPage = data(requestGroupVerifications(viewerUserId, group.groupId, cursor = nextCursor))
                remainingPage.path("records").texts("verificationId") shouldBe verificationIds.reversed().drop(20)
                remainingPage.path("nextCursor").isNull shouldBe true
            }

            test("오늘의 인증은 조회한 회원 시간대의 자정부터 다음 자정 전까지다") {
                // 로스앤젤레스는 12월 12일 01:00, 서울은 12월 12일 18:00이다.
                clock.reset(Instant.parse("2026-12-12T09:00:00Z"))
                val westernUserId = createUser("서쪽 회원", ZoneId.of("America/Los_Angeles"))
                val easternUserId = createUser("동쪽 회원")
                val group = createGroup(westernUserId)
                joinGroup(group.groupId, easternUserId)
                val promiseId = createPromise(group.ownerGroupMemberId, "책 읽기")
                val seoulDayStartsAt = Instant.parse("2026-12-11T15:00:00Z")
                val losAngelesDayStartsAt = Instant.parse("2026-12-12T08:00:00Z")
                val recordedAtUtcs = listOf(
                    seoulDayStartsAt.minusSeconds(1),
                    seoulDayStartsAt,
                    losAngelesDayStartsAt.minusSeconds(1),
                    losAngelesDayStartsAt,
                    seoulDayStartsAt.plusSeconds(86_399),
                    seoulDayStartsAt.plusSeconds(86_400),
                    losAngelesDayStartsAt.plusSeconds(86_399),
                    losAngelesDayStartsAt.plusSeconds(86_400),
                )
                recordedAtUtcs.forEach { createVerification(promiseId, it) }

                // 시간대가 없는 회원은 서울 날짜로, 시간대가 있는 회원은 자기 현지 날짜로 같은 모임의 오늘을 다르게 본다.
                val seoulRecordedAtUtcs = listOf(recordedAtUtcs[4], recordedAtUtcs[3], recordedAtUtcs[2], recordedAtUtcs[1])
                val losAngelesRecordedAtUtcs = listOf(recordedAtUtcs[6], recordedAtUtcs[5], recordedAtUtcs[4], recordedAtUtcs[3])
                todayVerifications(easternUserId, group.groupId).texts("recordedAtUtc") shouldBe seoulRecordedAtUtcs.map { it.toString() }
                todayVerifications(westernUserId, group.groupId).texts("recordedAtUtc") shouldBe losAngelesRecordedAtUtcs.map { it.toString() }
            }

            test("일광 절약 시간으로 23시간인 날도 조회한 회원의 다음 자정에서 오늘이 끝난다") {
                // 뉴욕은 2026-03-08 02:00에 시계를 한 시간 앞당긴다. 이날 자정은 05:00Z, 다음 자정은 04:00Z다.
                clock.reset(Instant.parse("2026-03-08T12:00:00Z"))
                val viewerUserId = createUser("뉴욕 회원", ZoneId.of("America/New_York"))
                val group = createGroup(viewerUserId)
                val promiseId = createPromise(group.ownerGroupMemberId, "책 읽기", startsOn = LocalDate.of(2026, 3, 8))
                val recordedAtUtcs = listOf("2026-03-08T04:59:59Z", "2026-03-08T05:00:00Z", "2026-03-09T03:59:59Z", "2026-03-09T04:00:00Z")
                recordedAtUtcs.forEach { createVerification(promiseId, Instant.parse(it)) }

                todayVerifications(viewerUserId, group.groupId).texts("recordedAtUtc") shouldBe listOf("2026-03-09T03:59:59Z", "2026-03-08T05:00:00Z")
            }
        }

        context("모임 관리 API") {
            context("POST /api/v1/groups/{groupId}/invite-code") {
                test("모임장이 재발급하면 새 코드를 반환하고 이전 코드로는 입장할 수 없다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)

                    val response = reissueInviteCode(ownerUserId, group.groupId)

                    response.status shouldBe 200
                    val inviteCode = data(response).path("inviteCode").asString()
                    inviteCode shouldNotBe group.inviteCode
                    data(requestInviteCode(ownerUserId, group.groupId)).path("inviteCode").asString() shouldBe inviteCode
                    assertError(join(createUser("이전 코드 회원"), group.inviteCode, group.groupId), ErrorCode.INVITE_CODE_CHANGED)
                    assertJoinSuccess(join(createUser("새 코드 회원"), inviteCode, group.groupId))
                }

                test("종료된 모임은 모임장도 초대 코드를 바꿀 수 없다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)
                    endGroup(group.groupId, clock.instant())

                    val response = reissueInviteCode(ownerUserId, group.groupId)

                    assertError(response, ErrorCode.GROUP_ENDED)
                    groupRepository.findById(group.groupId).orElseThrow().inviteCode shouldBe group.inviteCode
                }
            }

            context("DELETE /api/v1/groups/{groupId}/members/{groupMemberId}") {
                test("내보내면 새 초대 코드를 응답하고 이전 코드는 조회와 입장에서 모두 거절된다") {
                    val owner = createUser()
                    val friend = createUser()
                    val peer = createUser()
                    val newcomer = createUser()
                    val group = data(create(owner))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    join(peer, group.code(), group.id()).status shouldBe 200

                    val friendGroupMemberId = groupMemberId(group.id(), friend)
                    val response = call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner)

                    response.status shouldBe 200
                    data(response).properties().map { it.key }.toSet() shouldBe setOf("groupId", "inviteCode")
                    data(response).id() shouldBe group.id()
                    val newInviteCode = data(response).code()
                    newInviteCode shouldNotBe group.code()
                    newInviteCode.length shouldBe InviteCodePolicy.LENGTH
                    groupRepository.findById(group.id()).orElseThrow().inviteCode shouldBe newInviteCode
                    memberRepository.findByGroupIdAndUserId(group.id(), friend) shouldBe null
                    memberRepository.countByGroupId(group.id()) shouldBe 2L

                    // 이전 코드는 최초 조회에서 찾을 수 없고, 먼저 조회해 둔 모임 ID로 입장해도 코드 변경으로 거절된다.
                    assertError(getInviteCodeInfo(newcomer, group.code()), ErrorCode.INVITE_CODE_NOT_FOUND)
                    assertJoinError(join(newcomer, group.code(), group.id()), ErrorCode.INVITE_CODE_CHANGED)
                    assertJoinError(join(friend, group.code(), group.id()), ErrorCode.INVITE_CODE_CHANGED)

                    // 남은 참여자의 재요청은 이전 코드여도 같은 모임으로 이동하고, 새 코드로는 다른 회원을 초대할 수 있다.
                    assertJoinSuccess(join(peer, group.code(), group.id()))
                    data(getInviteCodeInfo(newcomer, newInviteCode)).id() shouldBe group.id()
                    assertJoinSuccess(join(newcomer, newInviteCode, group.id()))
                    memberRepository.countByGroupId(group.id()) shouldBe 3L
                }

                test("내보낸 참여자가 이 모임에 남긴 기록만 지우고 다른 모임과 다른 참여자의 기록은 남긴다") {
                    val records = createGroupRecords()
                    val recordIdsBefore = activeRecordIds()

                    val expelPath = "/api/v1/groups/${records.groupId}/members/${records.friendGroupMemberId}"
                    call(HttpMethod.DELETE, expelPath, records.ownerId).status shouldBe 200

                    assertOnlyFriendRecordsDeleted(records, recordIdsBefore)
                }

                test("내보낸 회원도 새 코드로 다시 입장할 수 있지만 만석이면 거절되고 이전 기록은 복원되지 않는다") {
                    val owner = createUser()
                    val friend = createUser()
                    val otherMember = createUser()
                    val group = data(create(owner, createGroupRequestFixture(capacity = 2)))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val formerGroupMemberId = groupMemberId(group.id(), friend)
                    val formerPromiseId = createPromise(formerGroupMemberId, "책 읽기")
                    val formerVerificationId = createVerification(formerPromiseId)
                    val formerCheerId = createCheer(owner, formerPromiseId)
                    val newInviteCode = data(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$formerGroupMemberId", owner),
                    ).code()

                    // 다른 회원이 빈자리를 먼저 채우면 내보낸 회원은 새 코드로도 입장할 수 없다.
                    assertJoinSuccess(join(otherMember, newInviteCode, group.id()))
                    assertJoinError(join(friend, newInviteCode, group.id()), ErrorCode.GROUP_CAPACITY_REACHED)

                    // 그 회원도 내보내 자리가 다시 비면 그때 발급된 코드로 입장한다.
                    val otherGroupMemberId = groupMemberId(group.id(), otherMember)
                    val latestInviteCode = data(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$otherGroupMemberId", owner),
                    ).code()
                    assertJoinSuccess(join(friend, latestInviteCode, group.id()))

                    val rejoined = requireNotNull(memberRepository.findByGroupIdAndUserId(group.id(), friend))
                    rejoined.id shouldNotBe formerGroupMemberId
                    rejoined.role shouldBe GroupMemberRole.MEMBER
                    isDeleted("group_members", formerGroupMemberId) shouldBe true
                    isDeleted("promises", formerPromiseId) shouldBe true
                    isDeleted("verifications", formerVerificationId) shouldBe true
                    isDeleted("cheers", formerCheerId) shouldBe true
                }

                test("새 코드 발급이 거듭 충돌하면 내보내기를 처리하지 않고 성공한 뒤에는 이전 코드를 다시 발급하지 않는다") {
                    val owner = createUser()
                    val friend = createUser()
                    val group = data(create(owner))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val friendGroupMemberId = groupMemberId(group.id(), friend)
                    val promiseId = createPromise(friendGroupMemberId, "책 읽기")
                    clearMocks(codeGenerator)
                    every { codeGenerator.generate() } returns group.code()

                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner),
                        ErrorCode.INVITE_CODE_GENERATION_FAILED,
                    )

                    verify(exactly = 3) { codeGenerator.generate() }
                    groupRepository.findById(group.id()).orElseThrow().inviteCode shouldBe group.code()
                    memberRepository.findByGroupIdAndUserId(group.id(), friend)?.id shouldBe friendGroupMemberId
                    isDeleted("promises", promiseId) shouldBe false

                    every { codeGenerator.generate() } returns "NEWCODE1"
                    data(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner),
                    ).code() shouldBe "NEWCODE1"
                    isDeleted("promises", promiseId) shouldBe true

                    // 교체된 이전 코드는 발급 이력에 남아 다른 모임에도 다시 쓰이지 않는다.
                    every { codeGenerator.generate() } returnsMany listOf(group.code(), "NEWCODE2")
                    data(create(owner)).code() shouldBe "NEWCODE2"
                }

                test("모임장 자신과 다른 모임의 참여자, 이미 내보낸 참여자는 내보낼 수 없고 초대 코드도 그대로다") {
                    val owner = createUser()
                    val friend = createUser()
                    val anotherOwner = createUser()
                    val group = data(create(owner))
                    val anotherGroup = data(create(anotherOwner))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val ownerGroupMemberId = groupMemberId(group.id(), owner)
                    val anotherGroupMemberId = groupMemberId(anotherGroup.id(), anotherOwner)
                    val expelledGroupMemberId = groupMemberId(group.id(), friend)
                    val latestInviteCode = data(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$expelledGroupMemberId", owner),
                    ).code()

                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$ownerGroupMemberId", owner),
                        ErrorCode.GROUP_OWNER_CANNOT_LEAVE,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$anotherGroupMemberId", owner),
                        ErrorCode.GROUP_MEMBER_NOT_FOUND,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$expelledGroupMemberId", owner),
                        ErrorCode.GROUP_MEMBER_NOT_FOUND,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/invalid", owner),
                        ErrorCode.GROUP_MEMBER_NOT_FOUND,
                    )

                    groupRepository.findById(group.id()).orElseThrow().inviteCode shouldBe latestInviteCode
                    memberRepository.countByGroupId(group.id()) shouldBe 1L
                    memberRepository.countByGroupId(anotherGroup.id()) shouldBe 1L
                }

                test("내보내기가 먼저 모임 행을 잠그면 기다리던 그 회원의 공약 수정과 삭제는 참여가 사라진 뒤 거절된다") {
                    for (method in listOf(HttpMethod.PUT, HttpMethod.DELETE)) {
                        val owner = createUser()
                        val friend = createUser()
                        val group = data(create(owner))
                        join(friend, group.code(), group.id()).status shouldBe 200
                        val friendGroupMemberId = groupMemberId(group.id(), friend)
                        val promiseId = createPromise(friendGroupMemberId, "책 읽기")
                        val verificationId = createVerification(promiseId)
                        val body = if (method == HttpMethod.PUT) promiseUpdateRequest() else null

                        val (expelled, rejectedWrite) = sendWhileGroupLocked(
                            group.id(),
                            listOf(
                                { call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner) },
                                { call(method, "/api/v1/promises/$promiseId", friend, body) },
                            ),
                        ) {
                            // 두 요청 모두 모임 행을 먼저 기다린다. 공약 행을 먼저 잠갔다면 여기서 잠금을 얻지 못한다.
                            database.queryForObject("select id from promises where id = ? for update nowait", String::class.java, promiseId)
                        }

                        expelled.status shouldBe 200
                        assertError(rejectedWrite, ErrorCode.FORBIDDEN)
                        isDeleted("promises", promiseId) shouldBe true
                        isDeleted("verifications", verificationId) shouldBe true
                        database.queryForObject("select version from promises where id = ?", Long::class.java, promiseId) shouldBe 1L
                    }
                }

                test("공약 수정이 먼저 모임 행을 잠그면 내보내기는 기다린 뒤 수정된 공약까지 숨긴다") {
                    val owner = createUser()
                    val friend = createUser()
                    val group = data(create(owner))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val friendGroupMemberId = groupMemberId(group.id(), friend)
                    val promiseId = createPromise(friendGroupMemberId, "책 읽기")

                    val (revised, expelled) = sendWhileGroupLocked(
                        group.id(),
                        listOf(
                            { call(HttpMethod.PUT, "/api/v1/promises/$promiseId", friend, promiseUpdateRequest()) },
                            { call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner) },
                        ),
                    )

                    revised.status shouldBe 200
                    expelled.status shouldBe 200
                    isDeleted("promises", promiseId) shouldBe true
                    database.queryForObject("select title from promises where id = ?", String::class.java, promiseId) shouldBe "수정한 공약"

                    // 수정이 올린 버전 위에 일괄 삭제가 한 번 더 올린다.
                    database.queryForObject("select version from promises where id = ?", Long::class.java, promiseId) shouldBe 2L
                }
            }

            context("DELETE /api/v1/groups/{groupId}/members/me") {
                test("나가면 이 모임에 남긴 내 기록만 사라지고 다른 모임과 다른 참여자의 기록은 남는다") {
                    val records = createGroupRecords()
                    val recordIdsBefore = activeRecordIds()

                    val response = call(HttpMethod.DELETE, "/api/v1/groups/${records.groupId}/members/me", records.friendId)

                    response.status shouldBe 200
                    data(response).isNull shouldBe true
                    assertOnlyFriendRecordsDeleted(records, recordIdsBefore)
                    groupRepository.findById(records.groupId).orElseThrow().inviteCode shouldBe records.inviteCode
                }

                test("나가도 초대 코드는 그대로이고 같은 코드로 다시 입장하면 새 참여가 되어 이전 기록이 돌아오지 않는다") {
                    val owner = createUser()
                    val friend = createUser()
                    val group = data(create(owner, createGroupRequestFixture(capacity = 2)))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val formerGroupMemberId = groupMemberId(group.id(), friend)
                    val formerPromiseId = createPromise(formerGroupMemberId, "책 읽기")

                    call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend).status shouldBe 200

                    groupRepository.findById(group.id()).orElseThrow().inviteCode shouldBe group.code()
                    memberRepository.countByGroupId(group.id()) shouldBe 1L
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend),
                        ErrorCode.GROUP_NOT_FOUND,
                    )

                    // 만석이던 모임에 빈자리가 생겨 같은 코드로 다시 입장할 수 있다.
                    data(getInviteCodeInfo(friend, group.code())).path("isAlreadyJoined").asBoolean() shouldBe false
                    assertJoinSuccess(join(friend, group.code(), group.id()))
                    groupMemberId(group.id(), friend) shouldNotBe formerGroupMemberId
                    isDeleted("promises", formerPromiseId) shouldBe true
                }

                test("모임장은 나가기를 요청할 수 없고 참여를 유지한다") {
                    val owner = createUser()
                    val group = data(create(owner))

                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", owner),
                        ErrorCode.GROUP_OWNER_CANNOT_LEAVE,
                    )

                    memberRepository.findByGroupIdAndUserId(group.id(), owner)?.role shouldBe GroupMemberRole.OWNER
                }

                test("같은 참여자의 나가기와 내보내기가 겹치면 먼저 모임 행을 잠근 요청만 처리한다") {
                    val owner = createUser()
                    val friend = createUser()
                    val leftFirst = data(create(owner))
                    val expelledFirst = data(create(owner))
                    join(friend, leftFirst.code(), leftFirst.id()).status shouldBe 200
                    join(friend, expelledFirst.code(), expelledFirst.id()).status shouldBe 200
                    val leftGroupMemberId = groupMemberId(leftFirst.id(), friend)
                    val expelledGroupMemberId = groupMemberId(expelledFirst.id(), friend)

                    // 나가기가 먼저면 내보낼 참여가 없어 초대 코드도 바뀌지 않는다.
                    val (left, rejectedExpel) = sendWhileGroupLocked(
                        leftFirst.id(),
                        listOf(
                            { call(HttpMethod.DELETE, "/api/v1/groups/${leftFirst.id()}/members/me", friend) },
                            { call(HttpMethod.DELETE, "/api/v1/groups/${leftFirst.id()}/members/$leftGroupMemberId", owner) },
                        ),
                    )
                    left.status shouldBe 200
                    assertError(rejectedExpel, ErrorCode.GROUP_MEMBER_NOT_FOUND)
                    groupRepository.findById(leftFirst.id()).orElseThrow().inviteCode shouldBe leftFirst.code()

                    // 내보내기가 먼저면 나가려던 회원은 이미 모임 밖이라 없는 모임과 같은 응답을 받는다.
                    val (expelled, rejectedLeave) = sendWhileGroupLocked(
                        expelledFirst.id(),
                        listOf(
                            { call(HttpMethod.DELETE, "/api/v1/groups/${expelledFirst.id()}/members/$expelledGroupMemberId", owner) },
                            { call(HttpMethod.DELETE, "/api/v1/groups/${expelledFirst.id()}/members/me", friend) },
                        ),
                    )
                    expelled.status shouldBe 200
                    assertError(rejectedLeave, ErrorCode.GROUP_NOT_FOUND)
                    groupRepository.findById(expelledFirst.id()).orElseThrow().inviteCode shouldBe data(expelled).code()
                    memberRepository.countByGroupId(leftFirst.id()) shouldBe 1L
                    memberRepository.countByGroupId(expelledFirst.id()) shouldBe 1L
                }

                test("같은 회원이 동시에 두 번 나가도 한 번만 처리한다") {
                    val owner = createUser()
                    val friend = createUser()
                    val group = data(create(owner))
                    join(friend, group.code(), group.id()).status shouldBe 200

                    val responses = parallel(
                        { call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend) },
                        { call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend) },
                    )

                    responses.map { it.status }.shouldContainExactlyInAnyOrder(200, 404)
                    memberRepository.countByGroupId(group.id()) shouldBe 1L
                }
            }

            context("모임 종료와 나가기, 내보내기가 내 달성 기록에 남기는 차이") {
                // 이전 날짜의 캘린더 달성률과 최고 연속 달성일이다. 종료는 기록을 남기고, 나가기와 내보내기는 모두 지운다.
                listOf(
                    Triple("종료", 100, 1),
                    Triple("나가기", 0, 0),
                    Triple("내보내기", 0, 0),
                ).forEach { (change, yesterdayAchievementRate, longestStreakDays) ->
                    test("${change} 뒤 어제 캘린더 달성률은 $yesterdayAchievementRate, 최고 연속 달성일은 ${longestStreakDays}이다") {
                        val owner = createUser()
                        val friend = createUser()
                        val group = data(create(owner))
                        join(friend, group.code(), group.id()).status shouldBe 200
                        val yesterday = today.minusDays(1)
                        val promiseId = createPromise(groupMemberId(group.id(), friend), "책 읽기", startsOn = yesterday)
                        createVerification(promiseId, clock.instant().minus(Duration.ofDays(1)))
                        val calendarPath = "/api/v1/home/calendar?startDate=$yesterday&endDate=$yesterday"
                        data(requestReadEndpoint(friend, calendarPath)).path("days").single().path("achievementRate").asInt() shouldBe 100
                        data(requestReadEndpoint(friend, "/api/v1/users/me/verification-streak")).path("longestStreakDays").asInt() shouldBe 1

                        val response = when (change) {
                            "종료" -> requestGroupEnd(owner, group.id())
                            "나가기" -> call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend)
                            else -> {
                                val friendGroupMemberId = groupMemberId(group.id(), friend)
                                call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner)
                            }
                        }

                        response.status shouldBe 200
                        val calendar = data(requestReadEndpoint(friend, calendarPath))
                        calendar.path("days").single().path("achievementRate").asInt() shouldBe yesterdayAchievementRate
                        val streak = data(requestReadEndpoint(friend, "/api/v1/users/me/verification-streak"))
                        streak.path("longestStreakDays").asInt() shouldBe longestStreakDays
                    }
                }
            }

            context("나간 뒤 다시 입장한 회원의 응원") {
                listOf("나가기", "내보내기").forEach { removal ->
                    test("${removal}로 보낸 응원이 지워진 회원은 다시 입장한 뒤 같은 인증과 공약에 다시 응원할 수 있다") {
                        val owner = createUser()
                        val friend = createUser()
                        val group = data(create(owner))
                        join(friend, group.code(), group.id()).status shouldBe 200
                        val ownerPromiseId = createPromise(groupMemberId(group.id(), owner), "책 읽기")
                        val ownerVerificationId = createVerification(ownerPromiseId)
                        sendPromiseCheer(friend, ownerPromiseId)
                        sendCheer(friend, "/api/v1/verifications/$ownerVerificationId/cheers").status shouldBe 201

                        val inviteCode = if (removal == "나가기") {
                            call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend).status shouldBe 200
                            group.code()
                        } else {
                            val friendGroupMemberId = groupMemberId(group.id(), friend)
                            data(
                                call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner),
                            ).code()
                        }
                        assertJoinSuccess(join(friend, inviteCode, group.id()))

                        // 나가며 숨겨진 응원은 버튼 상태에도 중복 판정에도 남지 않는다.
                        friendPromises(friend, group.id()).cheeredTodayByPromiseId() shouldBe mapOf(ownerPromiseId to false)
                        data(requestReadEndpoint(friend, "/api/v1/verifications/$ownerVerificationId")).path("cheered").asBoolean() shouldBe false
                        sendPromiseCheer(friend, ownerPromiseId)
                        sendCheer(friend, "/api/v1/verifications/$ownerVerificationId/cheers").status shouldBe 201

                        // 다시 보낸 응원끼리는 이전과 같이 하루 한 번, 인증마다 한 번으로 막는다.
                        assertError(sendCheer(friend, "/api/v1/promises/$ownerPromiseId/cheers"), ErrorCode.CHEER_ALREADY_SENT_TODAY)
                        assertError(sendCheer(friend, "/api/v1/verifications/$ownerVerificationId/cheers"), ErrorCode.CHEER_ALREADY_SENT)
                    }
                }
            }

            context("나가기, 내보내기와 같은 모임 행을 기다린 응원") {
                listOf("나가기", "내보내기").forEach { removal ->
                    test("${removal}가 먼저 모임 행을 잠그면 기다리던 응원은 그 회원이 받는 것도 보내는 것도 404로 거절된다") {
                        val owner = createUser()
                        val friend = createUser()
                        val group = data(create(owner))
                        join(friend, group.code(), group.id()).status shouldBe 200
                        val friendGroupMemberId = groupMemberId(group.id(), friend)
                        val ownerPromiseId = createPromise(groupMemberId(group.id(), owner), "책 읽기")
                        val friendPromiseId = createPromise(friendGroupMemberId, "책 읽기")
                        val removeFriend = {
                            if (removal == "나가기") {
                                call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend)
                            } else {
                                call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner)
                            }
                        }

                        val (removed, cheerToFriend, cheerFromFriend) = sendWhileGroupLocked(
                            group.id(),
                            listOf(
                                removeFriend,
                                { sendCheer(owner, "/api/v1/promises/$friendPromiseId/cheers") },
                                { sendCheer(friend, "/api/v1/promises/$ownerPromiseId/cheers") },
                            ),
                        )

                        // 응원은 잠금을 얻은 뒤 공약과 참여를 다시 읽는다. friend의 공약은 삭제됐고 friend는 모임 밖이라 둘 다 없는 공약과 같은 404다.
                        removed.status shouldBe 200
                        assertError(cheerToFriend, ErrorCode.PROMISE_NOT_FOUND)
                        assertError(cheerFromFriend, ErrorCode.PROMISE_NOT_FOUND)
                        database.queryForObject("select count(*) from cheers", Long::class.java) shouldBe 0L
                    }

                    test("응원이 먼저 모임 행을 잠그면 ${removal}는 응원 저장이 끝나길 기다린 뒤 방금 저장된 응원까지 지운다") {
                        val owner = createUser()
                        val friend = createUser()
                        val group = data(create(owner))
                        join(friend, group.code(), group.id()).status shouldBe 200
                        val friendGroupMemberId = groupMemberId(group.id(), friend)
                        val ownerPromiseId = createPromise(groupMemberId(group.id(), owner), "책 읽기")
                        val friendPromiseId = createPromise(friendGroupMemberId, "책 읽기")
                        val removeFriend = {
                            if (removal == "나가기") {
                                call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", friend)
                            } else {
                                call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", owner)
                            }
                        }

                        val (cheerToFriend, cheerFromFriend, removed) = sendWhileGroupLocked(
                            group.id(),
                            listOf(
                                { sendCheer(owner, "/api/v1/promises/$friendPromiseId/cheers") },
                                { sendCheer(friend, "/api/v1/promises/$ownerPromiseId/cheers") },
                                removeFriend,
                            ),
                        )

                        // 응원끼리는 공유 잠금이라 함께 저장되고, 쓰기 잠금이 필요한 나가기와 내보내기는 두 응원이 커밋된 뒤 처리된다.
                        cheerToFriend.status shouldBe 201
                        cheerFromFriend.status shouldBe 201
                        removed.status shouldBe 200
                        isDeleted("cheers", data(cheerToFriend).path("cheerId").asString()) shouldBe true
                        isDeleted("cheers", data(cheerFromFriend).path("cheerId").asString()) shouldBe true
                    }
                }
            }

            context("나가기와 내보내기의 권한과 대상 확인") {
                test("종료된 모임에서는 내보내기와 나가기를 409로 거절하고 참여와 기록, 초대 코드를 그대로 둔다") {
                    val records = createGroupRecords()
                    val recordIdsBefore = activeRecordIds()
                    endGroup(records.groupId, clock.instant())

                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${records.groupId}/members/${records.friendGroupMemberId}", records.ownerId),
                        ErrorCode.GROUP_ENDED,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${records.groupId}/members/me", records.friendId),
                        ErrorCode.GROUP_ENDED,
                    )

                    activeRecordIds() shouldBe recordIdsBefore
                    memberRepository.findByGroupIdAndUserId(records.groupId, records.friendId) shouldNotBe null
                    groupRepository.findById(records.groupId).orElseThrow().inviteCode shouldBe records.inviteCode
                }

                test("모임장이 아닌 참여자의 내보내기는 403이고 아무것도 바꾸지 않는다") {
                    val owner = createUser()
                    val friend = createUser()
                    val peer = createUser()
                    val group = data(create(owner, createGroupRequestFixture(name = "운동 모임", capacity = 3)))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    join(peer, group.code(), group.id()).status shouldBe 200
                    val ownerGroupMemberId = groupMemberId(group.id(), owner)
                    val peerGroupMemberId = groupMemberId(group.id(), peer)

                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$peerGroupMemberId", friend),
                        ErrorCode.GROUP_OWNER_ONLY,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$ownerGroupMemberId", friend),
                        ErrorCode.GROUP_OWNER_ONLY,
                    )

                    val stored = groupRepository.findById(group.id()).orElseThrow()
                    stored.name shouldBe "운동 모임"
                    stored.capacity shouldBe 3
                    stored.endedAt shouldBe null
                    stored.inviteCode shouldBe group.code()
                    memberRepository.countByGroupId(group.id()) shouldBe 3L
                }

                test("모임 밖 회원과 없는 모임, 형식이 틀린 모임 ID는 모두 404로 응답해 모임의 존재를 드러내지 않는다") {
                    val owner = createUser()
                    val friend = createUser()
                    val stranger = createUser()
                    val group = data(create(owner))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val friendGroupMemberId = groupMemberId(group.id(), friend)

                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", stranger),
                        ErrorCode.GROUP_NOT_FOUND,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", stranger),
                        ErrorCode.GROUP_NOT_FOUND,
                    )
                    for (missingGroupId in listOf("invalid", "0000000000000")) {
                        assertError(
                            call(HttpMethod.DELETE, "/api/v1/groups/$missingGroupId/members/$friendGroupMemberId", owner),
                            ErrorCode.GROUP_NOT_FOUND,
                        )
                        assertError(
                            call(HttpMethod.DELETE, "/api/v1/groups/$missingGroupId/members/me", owner),
                            ErrorCode.GROUP_NOT_FOUND,
                        )
                    }

                    // 종료된 모임도 모임 밖 회원에게는 종료 여부를 알려 주지 않는다.
                    endGroup(group.id(), clock.instant())
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", stranger),
                        ErrorCode.GROUP_NOT_FOUND,
                    )
                    assertError(
                        call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", stranger),
                        ErrorCode.GROUP_NOT_FOUND,
                    )
                    memberRepository.countByGroupId(group.id()) shouldBe 2L
                }

                test("로그인하지 않았거나 등록되지 않은 회원의 요청은 401이고 아무것도 바꾸지 않는다") {
                    val owner = createUser()
                    val friend = createUser()
                    val group = data(create(owner, createGroupRequestFixture(name = "운동 모임", capacity = 3)))
                    join(friend, group.code(), group.id()).status shouldBe 200
                    val friendGroupMemberId = groupMemberId(group.id(), friend)

                    for (userId in listOf(null, "unregistered-user")) {
                        assertError(
                            call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/$friendGroupMemberId", userId),
                            ErrorCode.UNAUTHORIZED,
                        )
                        assertError(
                            call(HttpMethod.DELETE, "/api/v1/groups/${group.id()}/members/me", userId),
                            ErrorCode.UNAUTHORIZED,
                        )
                    }

                    val stored = groupRepository.findById(group.id()).orElseThrow()
                    stored.name shouldBe "운동 모임"
                    stored.endedAt shouldBe null
                    stored.inviteCode shouldBe group.code()
                    memberRepository.countByGroupId(group.id()) shouldBe 2L
                }
            }

            context("POST /api/v1/groups/{groupId}/end") {
                test("모임장이 종료하면 종료 시각이 기록되고 기존 참여자는 인증을 계속 조회할 수 있다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)
                    val memberUserId = createUserInGroup(group.groupId, "참여 회원")
                    val promiseId = createPromise(group.ownerGroupMemberId, "책 읽기")
                    val verificationId = createVerification(promiseId)

                    val response = requestGroupEnd(ownerUserId, group.groupId)

                    response.status shouldBe 200
                    data(response).isNull shouldBe true
                    groupRepository.findById(group.groupId).orElseThrow().endedAt shouldBe clock.instant()
                    memberRepository.countByGroupId(group.groupId) shouldBe 2L
                    todayVerifications(memberUserId, group.groupId).texts("verificationId") shouldBe listOf(verificationId)
                }

                test("종료를 다시 요청해도 최초 종료 시각을 유지한다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)
                    val firstEndedAt = clock.instant()
                    requestGroupEnd(ownerUserId, group.groupId).status shouldBe 200
                    clock.advance(Duration.ofHours(1))

                    val response = requestGroupEnd(ownerUserId, group.groupId)

                    response.status shouldBe 200
                    data(response).isNull shouldBe true
                    groupRepository.findById(group.groupId).orElseThrow().endedAt shouldBe firstEndedAt
                }

                test("모임 종료 후에는 기존 초대 코드로 모임을 조회하거나 입장할 수 없다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)
                    val newcomerUserId = createUser("새 회원")

                    requestGroupEnd(ownerUserId, group.groupId).status shouldBe 200

                    assertError(getInviteCodeInfo(newcomerUserId, group.inviteCode), ErrorCode.INVITE_CODE_NOT_FOUND)
                    assertJoinError(join(newcomerUserId, group.inviteCode, group.groupId), ErrorCode.GROUP_ENDED)
                }

                test("모임 종료를 기다린 입장 요청은 GROUP_ENDED로 거절되고 참여가 생기지 않는다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)
                    val newcomerUserId = createUser("새 회원")

                    val response = requestDuringGroupChange(
                        changeGroup = { requestGroupEnd(ownerUserId, group.groupId).status shouldBe 200 },
                        request = { join(newcomerUserId, group.inviteCode, group.groupId) },
                    )

                    assertJoinError(response, ErrorCode.GROUP_ENDED)
                    memberRepository.findByGroupIdAndUserId(group.groupId, newcomerUserId) shouldBe null
                }

                test("모임 종료를 기다린 공약 응원은 GROUP_ENDED로 거절되고 저장되지 않는다") {
                    val ownerUserId = createUser("모임장")
                    val group = createGroup(ownerUserId)
                    val memberUserId = createUserInGroup(group.groupId, "참여 회원")
                    val promiseId = createPromise(group.ownerGroupMemberId, "책 읽기")

                    val response = requestDuringGroupChange(
                        changeGroup = { requestGroupEnd(ownerUserId, group.groupId).status shouldBe 200 },
                        request = { requestPromiseCheer(memberUserId, promiseId) },
                    )

                    assertError(response, ErrorCode.GROUP_ENDED)
                    database.queryForObject(
                        "select count(*) from cheers where promise_id = ? and sender_user_id = ?",
                        Long::class.java,
                        promiseId,
                        memberUserId,
                    ) shouldBe 0L
                }
            }

            context("모임 종료와 초대 코드 재발급 권한") {
                test("일반 참여자는 모임을 종료하거나 초대 코드를 변경할 수 없다") {
                    val group = createGroup(createUser("모임장"))
                    val memberUserId = createUserInGroup(group.groupId, "참여 회원")

                    assertManagementError(memberUserId, group.groupId, ErrorCode.GROUP_OWNER_ONLY)

                    val stored = groupRepository.findById(group.groupId).orElseThrow()
                    stored.endedAt shouldBe null
                    stored.inviteCode shouldBe group.inviteCode
                    memberRepository.countByGroupId(group.groupId) shouldBe 2L
                }

                test("종료된 모임도 일반 참여자에게는 모임장 권한 오류를 먼저 반환한다") {
                    val group = createGroup(createUser("모임장"))
                    val memberUserId = createUserInGroup(group.groupId, "참여 회원")
                    val endedAt = clock.instant()
                    endGroup(group.groupId, endedAt)
                    clock.advance(Duration.ofHours(1))

                    assertManagementError(memberUserId, group.groupId, ErrorCode.GROUP_OWNER_ONLY)

                    val stored = groupRepository.findById(group.groupId).orElseThrow()
                    stored.endedAt shouldBe endedAt
                    stored.inviteCode shouldBe group.inviteCode
                }

                test("참여하지 않은 회원에게는 모임의 존재와 종료 여부를 알리지 않는다") {
                    val group = createGroup(createUser("모임장"))
                    val strangerUserId = createUser("외부 회원")

                    assertManagementError(strangerUserId, group.groupId, ErrorCode.GROUP_NOT_FOUND)
                    endGroup(group.groupId, clock.instant())
                    assertManagementError(strangerUserId, group.groupId, ErrorCode.GROUP_NOT_FOUND)

                    groupRepository.findById(group.groupId).orElseThrow().inviteCode shouldBe group.inviteCode
                }

                test("없는 모임과 형식이 잘못된 모임 ID는 모두 404를 반환한다") {
                    val userId = createUser()

                    assertManagementError(userId, "0000000000000", ErrorCode.GROUP_NOT_FOUND)
                    assertManagementError(userId, "invalid", ErrorCode.GROUP_NOT_FOUND)
                }

                test("로그인하지 않았거나 등록되지 않은 회원의 요청은 401이고 모임을 변경하지 않는다") {
                    val group = createGroup(createUser("모임장"))

                    assertManagementError(null, group.groupId, ErrorCode.UNAUTHORIZED)
                    assertManagementError("unregistered-user", group.groupId, ErrorCode.UNAUTHORIZED)

                    val stored = groupRepository.findById(group.groupId).orElseThrow()
                    stored.endedAt shouldBe null
                    stored.inviteCode shouldBe group.inviteCode
                }
            }
        }
    }

    private fun requestGroupEnd(
        userId: String?,
        groupId: String,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/groups/$groupId/end") {
            if (userId != null) {
                with(jwt().jwt { it.subject(userId) })
            }
        }.andReturn().response
    }

    private fun assertManagementError(
        userId: String?,
        groupId: String,
        errorCode: ErrorCode,
    ) {
        assertError(requestGroupEnd(userId, groupId), errorCode)
        assertError(reissueInviteCode(userId, groupId), errorCode)
    }

    private fun call(
        method: HttpMethod,
        path: String,
        userId: String?,
        body: Any? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(body))
        }

        return mockMvc.perform(builder).andReturn().response
    }

    // 모임장과 friend, peer가 참여한 모임에 서로 주고받은 기록을 만들고, friend가 다른 모임에 남긴 기록도 함께 둔다.
    // friend가 나가거나 내보내질 때 사라져야 할 기록의 ID만 따로 모아 돌려준다.
    private fun createGroupRecords(): GroupRecordsFixture {
        val owner = createUser()
        val friend = createUser()
        val peer = createUser()
        val group = data(create(owner))
        val otherGroup = data(create(owner))
        join(friend, group.code(), group.id()).status shouldBe 200
        join(peer, group.code(), group.id()).status shouldBe 200
        join(friend, otherGroup.code(), otherGroup.id()).status shouldBe 200
        val friendGroupMemberId = groupMemberId(group.id(), friend)
        val friendOtherGroupMemberId = groupMemberId(otherGroup.id(), friend)

        // friend가 이 모임에 남긴 공약과 인증이다. 삭제한 공약은 인증, 응원과 함께 이미 숨겨져 세지 않는다.
        val verifiedPromiseId = createPromise(friendGroupMemberId, "책 읽기")
        val emptyPromiseId = createPromise(friendGroupMemberId, "책 읽기")
        val deletedPromiseId = createPromise(friendGroupMemberId, "책 읽기")
        val firstVerificationId = createVerification(verifiedPromiseId)
        val secondVerificationId = createVerification(verifiedPromiseId)
        val deletedPromiseCheerId = createCheer(owner, deletedPromiseId, createVerification(deletedPromiseId))
        call(HttpMethod.DELETE, "/api/v1/promises/$deletedPromiseId", friend).status shouldBe 200

        // 같은 모임의 다른 참여자가 남긴 기록이다. friend가 보낸 응원만 friend와 함께 사라진다.
        val ownerPromiseId = createPromise(groupMemberId(group.id(), owner), "책 읽기")
        val ownerVerificationId = createVerification(ownerPromiseId)
        val peerPromiseId = createPromise(groupMemberId(group.id(), peer), "책 읽기")
        createCheer(peer, ownerPromiseId)
        createCheer(owner, peerPromiseId)

        // friend가 다른 모임에서 주고받은 기록은 이 모임을 나가도 남는다.
        val otherGroupPromiseId = createPromise(friendOtherGroupMemberId, "책 읽기")
        createCheer(owner, otherGroupPromiseId, createVerification(otherGroupPromiseId))
        createCheer(friend, createPromise(groupMemberId(otherGroup.id(), owner), "책 읽기"))

        val receivedCheerIds = setOf(
            createCheer(owner, verifiedPromiseId),
            createCheer(peer, verifiedPromiseId, firstVerificationId),
            createCheer(owner, verifiedPromiseId, secondVerificationId),
        )
        val sentCheerIds = setOf(
            createCheer(friend, ownerPromiseId),
            createCheer(friend, ownerPromiseId, ownerVerificationId),
            createCheer(friend, peerPromiseId),
        )

        // 이미 삭제된 응원은 받은 응원과 보낸 응원 어느 쪽에도 세지 않는다.
        val deletedReceivedCheerId = createCheer(owner, emptyPromiseId)
        val deletedSentCheerId = createCheer(friend, peerPromiseId)
        softDelete(Cheer::class.java, deletedReceivedCheerId)
        softDelete(Cheer::class.java, deletedSentCheerId)

        // 이미 삭제된 공약과 응원은 이후 일괄 삭제가 다시 고치지 않아야 한다. 일괄 삭제가 남길 요청 시각과 겹치지 않게 시계를 옮긴다.
        val deletedCheerIds = setOf(deletedPromiseCheerId, deletedReceivedCheerId, deletedSentCheerId)
        clock.advance(Duration.ofMinutes(1))

        return GroupRecordsFixture(
            ownerId = owner,
            friendId = friend,
            groupId = group.id(),
            inviteCode = group.code(),
            friendGroupMemberId = friendGroupMemberId,
            otherGroupId = otherGroup.id(),
            friendOtherGroupMemberId = friendOtherGroupMemberId,
            friendPromiseIds = setOf(verifiedPromiseId, emptyPromiseId),
            friendVerificationIds = setOf(firstVerificationId, secondVerificationId),
            receivedCheerIds = receivedCheerIds,
            sentCheerIds = sentCheerIds,
            deletedPromiseId = deletedPromiseId,
            deletedCheerIds = deletedCheerIds,
            deletedRowStates = deletedRowStates(deletedPromiseId, deletedCheerIds),
        )
    }

    // 나가거나 내보낸 friend가 이 모임에 남긴 기록만 사라졌는지 삭제 전의 활성 ID와 비교한다.
    private fun assertOnlyFriendRecordsDeleted(
        records: GroupRecordsFixture,
        recordIdsBefore: Map<String, Set<String>>,
    ) {
        activeRecordIds() shouldBe mapOf(
            "promises" to recordIdsBefore.getValue("promises") - records.friendPromiseIds,
            "verifications" to recordIdsBefore.getValue("verifications") - records.friendVerificationIds,
            "cheers" to recordIdsBefore.getValue("cheers") - records.receivedCheerIds - records.sentCheerIds,
        )
        memberRepository.findByGroupIdAndUserId(records.groupId, records.friendId) shouldBe null
        memberRepository.findByGroupIdAndUserId(records.otherGroupId, records.friendId)?.id shouldBe records.friendOtherGroupMemberId
        memberRepository.countByGroupId(records.groupId) shouldBe 2L

        // 일괄 삭제는 요청 시각을 삭제 시각으로 남기고, 엔티티 삭제처럼 공약 버전을 올린다.
        for (promiseId in records.friendPromiseIds) {
            database.queryForObject("select deleted_at from promises where id = ?", Instant::class.java, promiseId) shouldBe clock.instant()
            database.queryForObject("select version from promises where id = ?", Long::class.java, promiseId) shouldBe 1L
        }

        // 이미 삭제된 공약과 응원은 일괄 삭제가 다시 고치지 않아 처음 삭제한 시각과 공약 버전이 그대로다.
        deletedRowStates(records.deletedPromiseId, records.deletedCheerIds) shouldBe records.deletedRowStates
    }

    private fun groupMemberId(
        groupId: String,
        userId: String,
    ): String {
        return requireNotNull(memberRepository.findByGroupIdAndUserId(groupId, userId)).id
    }

    // createPromise가 저장한 시작일과 기간을 그대로 보내고 제목만 바꾼다.
    private fun promiseUpdateRequest(): Map<String, Any> {
        return mapOf(
            "title" to "수정한 공약",
            "weeklyTargetDays" to 7,
            "dailyTargetCount" to 1,
            "startsOn" to today.toString(),
            "endsOn" to today.plusDays(27).toString(),
            "verificationMethods" to listOf("TEXT"),
        )
    }

    // 공약 응원은 보낸 사람과 공약이 같으면 하루 한 번이라, 응원마다 다른 날짜를 써서 여러 건을 만든다.
    private var promiseCheerDate = LocalDate.of(2026, 1, 1)

    private fun nextPromiseCheerDate(): LocalDate {
        promiseCheerDate = promiseCheerDate.plusDays(1)

        return promiseCheerDate
    }

    // 인증 ID를 주면 그 인증에, 주지 않으면 공약에 보낸 응원을 저장한다.
    private fun createCheer(
        senderUserId: String,
        promiseId: String,
        verificationId: String? = null,
    ): String {
        return transactions.execute {
            val cheer = if (verificationId == null) {
                promiseCheerFixture(senderUserId, promiseId, promiseCheerDate = nextPromiseCheerDate())
            } else {
                verificationCheerFixture(senderUserId, entityManager.find(Verification::class.java, verificationId))
            }
            entityManager.persist(cheer)

            cheer.id
        }
    }

    private fun isDeleted(
        tableName: String,
        id: String,
    ): Boolean {
        return database.queryForObject("select deleted_at is not null from $tableName where id = ?", Boolean::class.java, id)!!
    }

    private fun activeIds(
        tableName: String,
    ): Set<String> {
        return database.queryForList("select id from $tableName where deleted_at is null", String::class.java).filterNotNull().toSet()
    }

    private fun activeRecordIds(): Map<String, Set<String>> {
        return listOf("promises", "verifications", "cheers").associateWith { activeIds(it) }
    }

    // 이미 삭제된 공약의 삭제 시각과 버전, 응원의 삭제 시각과 수정 시각을 ID별로 읽는다. 뒤의 일괄 삭제가 이 행을 다시 고쳤는지 비교한다.
    private fun deletedRowStates(
        promiseId: String,
        cheerIds: Set<String>,
    ): Map<String, Map<String, Any?>> {
        val promiseState = database.queryForMap("select deleted_at, version from promises where id = ?", promiseId)
        val cheerStates = cheerIds.associateWith { database.queryForMap("select deleted_at, updated_at from cheers where id = ?", it) }

        return cheerStates + (promiseId to promiseState)
    }

    // 테스트가 모임 행을 잠근 동안 요청을 차례로 보내 모두 같은 행을 기다리게 한 뒤 잠금을 푼다.
    // PostgreSQL은 한 행의 잠금을 기다린 순서대로 넘겨주므로 먼저 보낸 요청이 먼저 처리된다.
    private fun sendWhileGroupLocked(
        groupId: String,
        requests: List<() -> MockHttpServletResponse>,
        whileWaiting: () -> Unit = {},
    ): List<MockHttpServletResponse> {
        val executor = Executors.newFixedThreadPool(requests.size)
        try {
            val pendingResponses = transactions.execute {
                database.queryForObject("select id from groups where id = ? for update", String::class.java, groupId)
                val submittedResponses = requests.mapIndexed { index, request ->
                    val pendingResponse = executor.submit(Callable { request() })
                    awaitGroupLockWaiters(index + 1)
                    pendingResponse
                }
                whileWaiting()
                submittedResponses
            }

            return pendingResponses.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    // 다른 연결의 요청이 모임 행 잠금을 기다리는 수를 확인한다. 잠금을 쥔 트랜잭션 안에서 부르므로 통계 스냅샷을 비워 최신 상태를 읽는다.
    private fun awaitGroupLockWaiters(
        waiterCount: Int,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            database.execute("select pg_stat_clear_snapshot()")
            val waiting = database.queryForObject(
                "select count(*) from pg_stat_activity where pid <> pg_backend_pid() and wait_event_type = 'Lock' and query ilike '%groups%'",
                Int::class.java,
            )
            if (waiting == waiterCount) {
                return
            }
            Thread.sleep(20)
        }

        error("모임 행 잠금을 기다리는 요청이 ${waiterCount}개가 되지 않았습니다.")
    }

    private class GroupRecordsFixture(
        val ownerId: String,
        val friendId: String,
        val groupId: String,
        val inviteCode: String,
        val friendGroupMemberId: String,
        val otherGroupId: String,
        val friendOtherGroupMemberId: String,
        val friendPromiseIds: Set<String>,
        val friendVerificationIds: Set<String>,
        val receivedCheerIds: Set<String>,
        val sentCheerIds: Set<String>,
        val deletedPromiseId: String,
        val deletedCheerIds: Set<String>,
        val deletedRowStates: Map<String, Map<String, Any?>>,
    )

    private fun createUser(
        nickname: String? = null,
        timeZone: ZoneId? = null,
    ): String {
        userSequence++
        val user = userFixture(SocialProvider.GOOGLE, "group-user-$userSequence", nickname ?: "모임회원$userSequence")
        timeZone?.let(user::updateTimeZone)

        return userRepository.saveAndFlush(user).id
    }

    private fun create(
        userId: String?,
        request: Any = createGroupRequestFixture(),
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/groups") {
            if (userId != null) {
                with(jwt().jwt { it.subject(userId) })
            }
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun getInviteCodeInfo(
        userId: String,
        inviteCode: String,
    ): MockHttpServletResponse {
        return postCode("/api/v1/groups/invitations", userId, inviteCode)
    }

    private fun join(
        userId: String,
        inviteCode: String,
        groupId: String = fixtureGroupId(inviteCode),
    ): MockHttpServletResponse {
        return postCode("/api/v1/groups/$groupId/members", userId, inviteCode)
    }

    // 일반 시나리오는 생성한 테스트 모임을 찾고, 상태 변경 시나리오는 조회 당시의 ID를 명시해서 보낸다.
    private fun fixtureGroupId(
        inviteCode: String,
    ): String {
        return groupRepository.findByInviteCode(inviteCode.trim().uppercase())?.id ?: "0000000000000"
    }

    private fun postCode(
        path: String,
        userId: String?,
        inviteCode: String,
    ): MockHttpServletResponse {
        return postInvitationRequest(path, userId, mapOf("inviteCode" to inviteCode))
    }

    private fun postInvitationRequest(
        path: String,
        userId: String?,
        request: Map<String, String?>,
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            if (userId != null) {
                with(jwt().jwt { it.subject(userId) })
            }
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        return jsonMapper.readTree(response.contentAsString).path("data")
    }

    private fun JsonNode.id(): String {
        return path("groupId").asString()
    }

    private fun JsonNode.code(): String {
        return path("inviteCode").asString()
    }

    private fun assertError(
        response: MockHttpServletResponse,
        errorCode: ErrorCode,
    ) {
        response.status shouldBe errorCode.status.value()
        jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe errorCode.code
        jsonMapper.readTree(response.contentAsString).path("message").asString() shouldBe errorCode.message
    }

    private fun assertJoinSuccess(
        response: MockHttpServletResponse,
    ) {
        response.status shouldBe 200
        jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "OK"
        data(response).properties().map { it.key }.toSet() shouldBe setOf("groupId")
    }

    private fun assertJoinError(
        response: MockHttpServletResponse,
        errorCode: ErrorCode,
    ) {
        assertError(response, errorCode)

        // 입장 거절 세 경우는 기존 오류 코드와 문구만 다르고 카드 정보 구조는 동일하다.
        jsonMapper.readTree(response.contentAsString).properties().map { it.key }.toSet() shouldBe setOf("status", "code", "message", "data")
        data(response).properties().map { it.key }.toSet() shouldBe setOf("groupInfo")
        data(response).path("groupInfo").properties().map { it.key }.toSet() shouldBe setOf(
            "groupId", "groupName", "ownerNickname", "maxMemberCount", "currentMemberCount", "isAlreadyJoined", "isFull",
        )
    }

    // MockMvc로 실행한 변경을 커밋하기 전에 별도 연결의 후속 요청이 실제로 잠금을 기다리는지 확인한다.
    private fun requestDuringGroupChange(
        changeGroup: () -> Unit,
        request: () -> MockHttpServletResponse,
    ): MockHttpServletResponse {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val waitingRequest = transactions.execute {
                changeGroup()
                val pending = executor.submit(Callable { request() })
                awaitGroupLockWait()
                pending
            }

            // 변경 트랜잭션이 커밋되어 잠금이 풀린 뒤에만 후속 요청의 결과를 기다린다.
            return waitingRequest.get(10, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    // 다른 테스트의 잠금 대기와 구분하기 위해 현재 연결이 직접 막고 있는 요청만 찾는다.
    private fun awaitGroupLockWait() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val waiting = database.queryForObject(
                "select exists (select 1 from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid)))",
                Boolean::class.java,
            )
            if (waiting == true) {
                return
            }
            Thread.sleep(10)
        }

        error("후속 요청이 모임 변경 트랜잭션의 잠금을 기다리지 않았습니다.")
    }

    private fun parallel(
        vararg actions: () -> MockHttpServletResponse,
    ): List<MockHttpServletResponse> {
        val executor = Executors.newFixedThreadPool(actions.size)
        val start = CountDownLatch(1)
        try {
            val futures = actions.map { action ->
                executor.submit(
                    Callable {
                        start.await()
                        action()
                    },
                )
            }
            start.countDown()

            return futures.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun createUserInGroup(
        groupId: String,
        nickname: String,
    ): String {
        val userId = createUser(nickname)
        joinGroup(groupId, userId)

        return userId
    }

    // 조회 테스트도 기존 생성 요청 헬퍼와 FixtureMonkey 요청값으로 실제 모임을 준비한다.
    private fun createGroup(
        ownerUserId: String,
        groupName: String = "책 읽는 모임",
    ): GroupFixture {
        val response = create(ownerUserId, createGroupRequestFixture(name = groupName))
        response.status shouldBe 201

        val group = data(response)
        val ownerGroupMemberId = requireNotNull(memberRepository.findByGroupIdAndUserId(group.id(), ownerUserId)).id

        return GroupFixture(group.id(), group.code(), ownerGroupMemberId)
    }

    private fun joinGroup(
        groupId: String,
        userId: String,
    ): String {
        val group = groupRepository.findById(groupId).orElseThrow()
        val response = join(userId, group.inviteCode, groupId)
        assertJoinSuccess(response)

        return requireNotNull(memberRepository.findByGroupIdAndUserId(groupId, userId)).id
    }

    private fun endGroup(
        groupId: String,
        endedAt: Instant,
    ) {
        transactions.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(endedAt) }
    }

    private fun createPromise(
        groupMemberId: String,
        title: String,
        weeklyTargetDays: Int = 7,
        dailyTargetCount: Int = 1,
        startsOn: LocalDate = today,
        endsOn: LocalDate = startsOn.plusDays(27),
    ): String {
        return transactions.execute {
            // 시작일을 요청한 날로 넘겨 지난 날짜에 시작한 공약도 생성 규칙을 그대로 거치게 한다.
            val promise = promiseFixture(groupMemberId, title, startsOn, endsOn, weeklyTargetDays, dailyTargetCount)
            entityManager.persist(promise)

            promise.id
        }
    }

    private fun createVerification(
        promiseId: String,
        recordedAtUtc: Instant = clock.instant(),
        content: String = "오늘도 공약을 실천하고 인증을 남겼어요.",
    ): String {
        return transactions.execute {
            val authorLocalDate = recordedAtUtc.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
            val verification = verificationFixture(promiseId, recordedAtUtc, content, authorLocalDate)
            entityManager.persist(verification)

            verification.id
        }
    }

    // 운영 코드의 삭제와 같은 경로인 엔티티의 @SQLDelete로 소프트 삭제한다.
    private fun softDelete(
        entityClass: Class<*>,
        id: String,
    ) {
        transactions.executeWithoutResult { entityManager.remove(entityManager.find(entityClass, id)) }
    }

    private fun reissueInviteCode(
        userId: String?,
        groupId: String,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/groups/$groupId/invite-code") {
            if (userId != null) {
                with(jwt().jwt { it.subject(userId) })
            }
        }.andReturn().response
    }

    private fun requestInviteCode(
        userId: String?,
        groupId: String,
    ): MockHttpServletResponse {
        return requestReadEndpoint(userId, "/api/v1/groups/$groupId/invite-code")
    }

    private fun requestGroupVerifications(
        userId: String?,
        groupId: String,
        cursor: String? = null,
        size: String? = null,
    ): MockHttpServletResponse {
        return requestReadEndpoint(userId, "/api/v1/groups/$groupId/verifications", cursor, size)
    }

    private fun requestReadEndpoint(
        userId: String?,
        path: String,
        cursor: String? = null,
        size: String? = null,
    ): MockHttpServletResponse {
        return mockMvc.get(path) {
            if (userId != null) {
                with(jwt().jwt { it.subject(userId) })
            }
            cursor?.let { param("cursor", it) }
            size?.let { param("size", it) }
        }.andReturn().response
    }

    private fun requestGroups(
        userId: String?,
        status: String? = null,
        cursor: String? = null,
        size: String? = null,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/groups") {
            if (userId != null) {
                with(jwt().jwt { it.subject(userId) })
            }
            status?.let { param("status", it) }
            cursor?.let { param("cursor", it) }
            size?.let { param("size", it) }
        }.andReturn().response
    }

    private fun requestGroupDetail(
        userId: String?,
        groupId: String,
    ): MockHttpServletResponse {
        return requestReadEndpoint(userId, "/api/v1/groups/$groupId")
    }

    private fun promiseCount(
        userId: String,
        groupId: String,
        tab: String,
    ): Int {
        val response = requestReadEndpoint(userId, "/api/v1/groups/$groupId/promises/$tab")
        response.status shouldBe 200

        return data(response).path("promiseCount").asInt()
    }

    private fun groupCards(
        userId: String,
        status: String? = null,
    ): JsonNode {
        val response = requestGroups(userId, status)
        response.status shouldBe 200
        val groupCards = data(response).path("groups")
        groupCards.isArray shouldBe true

        return groupCards
    }

    private fun groupDetail(
        userId: String,
        groupId: String,
    ): JsonNode {
        val response = requestGroupDetail(userId, groupId)
        response.status shouldBe 200

        return data(response)
    }

    private fun sendPromiseCheer(
        senderUserId: String,
        promiseId: String,
    ) {
        requestPromiseCheer(senderUserId, promiseId).status shouldBe 201
    }

    private fun requestPromiseCheer(
        senderUserId: String,
        promiseId: String,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/promises/$promiseId/cheers") {
            with(jwt().jwt { it.subject(senderUserId) })
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(sendCheerRequestFixture())
        }.andReturn().response
    }

    // 공약 응원과 인증 응원 API에 같은 본문을 보내고 응답을 그대로 돌려준다. 거절 응답도 확인할 때 쓴다.
    private fun sendCheer(
        senderUserId: String,
        path: String,
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            with(jwt().jwt { it.subject(senderUserId) })
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(sendCheerRequestFixture())
        }.andReturn().response
    }

    // 공약 카드 배열의 응원 버튼 상태를 공약 ID별로 모은다.
    private fun JsonNode.cheeredTodayByPromiseId(): Map<String, Boolean> {
        return values().associate { it.path("promiseId").asString() to it.path("cheeredToday").asBoolean() }
    }

    private fun myPromises(
        userId: String,
        groupId: String,
    ): JsonNode {
        return data(requestReadEndpoint(userId, "/api/v1/groups/$groupId/promises/me")).path("promises")
    }

    private fun friendPromises(
        userId: String,
        groupId: String,
    ): JsonNode {
        return data(requestReadEndpoint(userId, "/api/v1/groups/$groupId/promises/friends")).path("promises")
    }

    private fun todayVerifications(
        userId: String,
        groupId: String,
    ): JsonNode {
        return data(requestGroupVerifications(userId, groupId)).path("records")
    }

    private fun JsonNode.texts(
        fieldName: String,
    ): List<String> {
        return values().map { it.path(fieldName).asString() }
    }

    private fun JsonNode.numbers(
        fieldName: String,
    ): List<Int> {
        return values().map { it.path(fieldName).asInt() }
    }

    // 요청 한 번에 Hibernate가 준비한 SQL 문장 수를 센다. 데이터가 늘어도 같은 수인지 비교하는 데 쓴다.
    private fun countStatements(
        expectedStatus: Int = 200,
        request: () -> MockHttpServletResponse,
    ): Long {
        val statistics = entityManager.entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        statistics.isStatisticsEnabled = true
        statistics.clear()
        try {
            request().status shouldBe expectedStatus

            return statistics.prepareStatementCount
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }
}
