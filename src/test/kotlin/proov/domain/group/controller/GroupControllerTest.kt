package proov.domain.group.controller

import com.ninjasquad.springmockk.MockkSpyBean
import io.hypersistence.tsid.TSID
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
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
import proov.domain.group.policy.GroupInviteCodePolicy
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.event.UserWithdrawn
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
    @Autowired private val events: ApplicationEventPublisher,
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

            test("모임과 방장 참여를 저장하고 모임 IDX와 초대 코드만 반환한다") {
                val owner = createUser()
                val response = create(owner)
                response.status shouldBe 201

                val createdGroup = data(response)
                createdGroup.properties().map { it.key }.toSet() shouldBe setOf("groupId", "inviteCode")
                TSID.isValid(createdGroup.id()) shouldBe true
                createdGroup.code().length shouldBe GroupInviteCodePolicy.LENGTH
                groupRepository.findById(createdGroup.id()).orElseThrow().inviteCode shouldBe createdGroup.code()

                val membership = requireNotNull(memberRepository.findByGroupIdAndUserId(createdGroup.id(), owner))
                TSID.isValid(membership.id) shouldBe true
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
                database.update("delete from issued_group_invite_codes where code = ?", legacyGroup.code())
                database.update("insert into issued_group_invite_codes (code, created_at, updated_at) values (?, statement_timestamp(), statement_timestamp())", "RETIRED1")
                every { codeGenerator.generate() } returnsMany listOf(legacyGroup.code(), "RETIRED1", "ILOU1234")

                val created = data(create(owner))
                created.code() shouldBe "ILOU1234"
                val member = createUser()
                data(getInvitationPreview(member, "ilou1234")).id() shouldBe created.id()
                join(member, "ILOU1234").status shouldBe 200
            }

            test("코드 충돌이 반복되면 제한된 횟수 후 503이며 반쪽 모임을 남기지 않는다") {
                val userId = createUser()
                val code = data(create(userId)).path("inviteCode").asString()
                clearMocks(codeGenerator)
                every { codeGenerator.generate() } returns code

                assertError(
                    create(userId),
                    ErrorCode.GROUP_CREATION_UNAVAILABLE,
                )

                groupRepository.count() shouldBe 1L
                memberRepository.count() shouldBe 1L
                verify(exactly = 3) { codeGenerator.generate() }
            }
        }

        context("모임 초대") {
            test("방장과 참여자는 초대 코드를 조회할 수 있다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))
                join(
                    member,
                    group.code(),
                ).status shouldBe 200

                data(
                    getInvitationCode(
                        owner,
                        group.id(),
                    ),
                ).path("inviteCode").asString() shouldBe group.code()
                data(
                    getInvitationCode(
                        member,
                        group.id(),
                    ),
                ).path("inviteCode").asString() shouldBe group.code()
            }

            test("참여하지 않은 회원에게는 코드를 공개하지 않는다") {
                val owner = createUser()
                val stranger = createUser()
                val group = data(create(owner))

                assertError(
                    getInvitationCode(
                        stranger,
                        group.id(),
                    ),
                    ErrorCode.GROUP_ACCESS_DENIED,
                )
            }

            test("잘못된 모임 IDX는 400이다") {
                assertError(
                    getInvitationCode(
                        createUser(),
                        "invalid",
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("초대 코드의 앞뒤 공백과 소문자를 보정해 모임을 확인한다") {
                val owner = createUser()
                val stranger = createUser()
                val group = data(create(owner))

                val response = getInvitationPreview(
                    stranger,
                    "  " + group.code().lowercase() + "  ",
                )

                response.status shouldBe 200
                data(response).path("groupId").asString() shouldBe group.id()
                data(response).path("ownerNickname").asString() shouldBe "모임회원1"
                data(response).path("memberCount").asLong() shouldBe 1L
                data(response).path("isJoined").asBoolean() shouldBe false
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                memberRepository.findByGroupIdAndUserId(group.id(), stranger) shouldBe null
            }

            test("정원이 찬 모임도 조회는 성공하고 가입 불가 정보만 반환한다") {
                val owner = createUser()
                val stranger = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 1)))

                val response = getInvitationPreview(stranger, group.code())

                response.status shouldBe 200
                data(response).path("isFull").asBoolean() shouldBe true
                data(response).path("isJoined").asBoolean() shouldBe false
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                memberRepository.findByGroupIdAndUserId(group.id(), stranger) shouldBe null
            }

            test("가입 직후 초대 확인의 참여 여부와 현재 인원, 만석 여부가 일치한다") {
                val owner = createUser()
                val member = createUser()
                val code = data(create(owner, mapOf("name" to "모임", "capacity" to 2))).code()

                join(member, code).status shouldBe 200

                val preview = data(getInvitationPreview(member, code))
                preview.path("memberCount").asLong() shouldBe 2L
                preview.path("isJoined").asBoolean() shouldBe true
                preview.path("isFull").asBoolean() shouldBe true
                preview.path("ownerNickname").asString() shouldBe "모임회원1"
            }

            test("존재하지 않는 초대 코드는 404이다") {
                assertError(
                    getInvitationPreview(
                        createUser(),
                        "Z".repeat(GroupInviteCodePolicy.LENGTH),
                    ),
                    ErrorCode.GROUP_NOT_FOUND,
                )
            }

            test("형식이 잘못된 초대 코드는 400이다") {
                val userId = createUser()
                assertError(
                    getInvitationPreview(userId, "bad-code"),
                    ErrorCode.INVALID_INPUT,
                )
                assertError(
                    getInvitationPreview(userId, "ABCD123"),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("영문과 숫자 이외의 문자는 대문자로 바뀌어도 조회와 가입에서 거절한다") {
                val member = createUser()
                val invalidCode = "ABC1234ı"

                assertError(getInvitationPreview(member, invalidCode), ErrorCode.INVALID_INPUT)
                assertError(join(member, invalidCode), ErrorCode.INVALID_INPUT)
            }

            test("8자리를 넘는 초대 코드는 거절한다") {
                assertError(
                    getInvitationPreview(
                        createUser(),
                        "A".repeat(12),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("빈 초대 코드는 400이다") {
                assertError(
                    getInvitationPreview(
                        createUser(),
                        "",
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }
        }

        context("POST /api/v1/groups/join") {
            test("가입한 모임과 참여 IDX, 역할만 반환한다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))

                val response = join(member, group.code())

                response.status shouldBe 200
                val joined = data(response)
                joined.properties().map { it.key }.toSet() shouldBe setOf("groupId", "groupMemberId", "role")
                joined.id() shouldBe group.id()
                val membership = requireNotNull(memberRepository.findByGroupIdAndUserId(group.id(), member))
                joined.path("groupMemberId").asString() shouldBe membership.id
                joined.path("role").asString() shouldBe GroupMemberRole.MEMBER.name
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("이미 가입한 요청은 같은 참여 IDX를 반환한다") {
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

                val second = data(
                    join(
                        member,
                        group.code(),
                    ),
                )

                second.path("groupMemberId").asString() shouldBe first.path("groupMemberId").asString()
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

                assertError(
                    join(
                        member,
                        group.code(),
                    ),
                    ErrorCode.GROUP_FULL,
                )
                data(
                    getInvitationPreview(
                        member,
                        group.code(),
                    ),
                ).path("isFull").asBoolean() shouldBe true
            }

            test("미리보기 후 다른 회원이 마지막 자리에 가입하면 가입 버튼을 누른 회원에게 GROUP_FULL을 반환한다") {
                val owner = createUser()
                val viewer = createUser()
                val otherMember = createUser()
                val group = data(create(owner, createGroupRequestFixture(capacity = 2)))
                val code = group.code()

                val preview = data(getInvitationPreview(viewer, code))
                preview.path("memberCount").asLong() shouldBe 1L
                preview.path("isFull").asBoolean() shouldBe false

                join(otherMember, code).status shouldBe 200

                assertError(join(viewer, code), ErrorCode.GROUP_FULL)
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

                parallel(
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
                    .shouldContainExactlyInAnyOrder(200, 409)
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
                    .shouldContainExactlyInAnyOrder(200, 200)
                memberRepository.countByGroupId(group.id()) shouldBe 2L
            }

            test("미리보기 후 코드가 교체되면 기존 코드는 거절되고 새 코드로 가입할 수 있다") {
                val owner = createUser()
                val viewer = createUser()
                val previousCode = "OLDCODE1"
                val currentCode = "NEWCODE2"
                every { codeGenerator.generate() } returns previousCode
                val group = data(create(owner))

                getInvitationPreview(viewer, previousCode).status shouldBe 200
                transactions.executeWithoutResult {
                    val lockedGroup = requireNotNull(groupRepository.findLockedById(group.id()))
                    lockedGroup.replaceInviteCode(currentCode)
                }

                assertError(getInvitationPreview(viewer, previousCode), ErrorCode.GROUP_NOT_FOUND)
                assertError(join(viewer, previousCode), ErrorCode.GROUP_NOT_FOUND)
                memberRepository.findByGroupIdAndUserId(group.id(), viewer) shouldBe null
                join(viewer, currentCode).status shouldBe 200
            }

            test("종료된 모임은 초대 조회와 가입을 거절한다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))
                database.update(
                    "update groups set ended_at = now() where id = ?",
                    group.id(),
                )

                assertError(
                    join(
                        member,
                        group.code(),
                    ),
                    ErrorCode.GROUP_CLOSED,
                )
                assertError(
                    getInvitationPreview(
                        member,
                        group.code(),
                    ),
                    ErrorCode.GROUP_CLOSED,
                )
                assertError(
                    getInvitationCode(
                        owner,
                        group.id(),
                    ),
                    ErrorCode.GROUP_CLOSED,
                )
            }
        }

        context("계정 탈퇴와 모임 참여") {
            test("탈퇴 트랜잭션이 롤백되면 방장 참여와 모임 상태도 복원된다") {
                val owner = createUser()
                val group = data(create(owner))
                transactions.executeWithoutResult { transaction ->
                    userRepository.findByIdForUpdate(owner)
                    events.publishEvent(UserWithdrawn(owner))
                    transaction.setRollbackOnly()
                }

                groupRepository.findById(group.id()).orElseThrow().endedAt shouldBe null
                memberRepository.countByGroupId(group.id()) shouldBe 1L
            }

            test("참여자가 계정을 탈퇴하면 자리를 반환한다") {
                val owner = createUser()
                val member = createUser()
                val group = data(
                    create(
                        owner,
                        createGroupRequestFixture(capacity = 2),
                    ),
                )
                join(
                    member,
                    group.code(),
                )

                publishWithdrawal(member)

                memberRepository.countByGroupId(group.id()) shouldBe 1L
                join(
                    createUser(),
                    group.code(),
                ).status shouldBe 200
            }

            test("방장이 계정을 탈퇴하면 모임을 종료해 방장 없는 모임을 남기지 않는다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))
                join(
                    member,
                    group.code(),
                )

                publishWithdrawal(owner)

                (groupRepository.findById(group.id()).orElseThrow().endedAt != null) shouldBe true
                assertError(
                    getInvitationPreview(
                        member,
                        group.code(),
                    ),
                    ErrorCode.GROUP_CLOSED,
                )
            }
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

    private fun getInvitationCode(
        userId: String,
        groupId: String,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/groups/" + groupId + "/invitation-code") {
            with(jwt().jwt { it.subject(userId) })
        }.andReturn().response
    }

    private fun getInvitationPreview(
        userId: String,
        inviteCode: String,
    ): MockHttpServletResponse {
        return postCode("/api/v1/groups/invitations/preview", userId, inviteCode)
    }

    private fun join(
        userId: String,
        inviteCode: String,
    ): MockHttpServletResponse {
        return postCode("/api/v1/groups/join", userId, inviteCode)
    }

    private fun postCode(
        path: String,
        userId: String,
        inviteCode: String,
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            with(jwt().jwt { it.subject(userId) })
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("inviteCode" to inviteCode))
        }.andReturn().response
    }

    private fun publishWithdrawal(
        userId: String,
    ) {
        transactions.executeWithoutResult {
            userRepository.findByIdForUpdate(userId) ?: error("탈퇴할 회원이 필요합니다.")
            events.publishEvent(UserWithdrawn(userId))
        }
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
    }

    private fun parallel(
        vararg actions: () -> MockHttpServletResponse,
    ): List<Int> {
        val executor = Executors.newFixedThreadPool(actions.size)
        val start = CountDownLatch(1)
        try {
            val futures = actions.map { action ->
                executor.submit(
                    Callable {
                        start.await()
                        action().status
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
