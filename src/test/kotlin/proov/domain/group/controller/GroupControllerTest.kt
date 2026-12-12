package proov.domain.group.controller

import com.ninjasquad.springmockk.MockkSpyBean
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.policy.InviteCodePolicy
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.fixtures.createGroupRequestFixture
import proov.global.exception.ErrorCode
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
class GroupControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val groupRepository: GroupRepository,
    @Autowired private val memberRepository: GroupMemberRepository,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val transactions: TransactionTemplate,
) : IntegrationSpec() {
    @field:MockkSpyBean
    private lateinit var codeGenerator: InviteCodeGenerator

    private var userSequence = 0

    init {
        beforeTest {
            userSequence = 0
            clearMocks(codeGenerator)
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
                val owner = createUser()
                val viewer = createUser()
                val group = data(create(owner))
                val changed = CountDownLatch(1)
                val release = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val change = executor.submit(Callable {
                        transactions.executeWithoutResult {
                            database.update("update groups set invite_code = ? where id = ?", "CHANGED1", group.id())
                            changed.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                        }
                    })
                    changed.await(5, TimeUnit.SECONDS) shouldBe true
                    val entering = executor.submit(Callable { join(viewer, group.code(), group.id()) })

                    awaitGroupLockWait()
                    release.countDown()
                    change.get(10, TimeUnit.SECONDS)

                    assertJoinError(entering.get(10, TimeUnit.SECONDS), ErrorCode.INVITE_CODE_CHANGED)
                    memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
                } finally {
                    release.countDown()
                    executor.shutdownNow()
                }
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

        test("생성 완료 코드와 입장 실패 정보는 별도 조회 API 없이 각각의 응답에서 받는다") {
            val owner = createUser()
            val group = data(create(owner))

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
    }

    private fun createUser(): String {
        userSequence++
        val nickname = "모임회원$userSequence"
        val user = User.create(SocialProvider.GOOGLE, "group-user-$userSequence", nickname, nickname)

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

    // 실제 PostgreSQL에서 입장 SELECT가 해당 모임 행의 잠금을 기다리는지 확인한다.
    private fun awaitGroupLockWait() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val waiting = database.queryForObject(
                "select exists (select 1 from pg_stat_activity where pid <> pg_backend_pid() and wait_event_type = 'Lock' and query ilike '%groups%')",
                Boolean::class.java,
            )
            if (waiting == true) {
                return
            }
            Thread.yield()
        }

        error("입장 요청이 모임 행 잠금을 기다리지 않았습니다.")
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
}
