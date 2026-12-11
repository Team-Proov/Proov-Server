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
import jakarta.persistence.EntityManager
import org.awaitility.Awaitility.await
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.policy.GroupInviteCodePolicy
import proov.domain.promise.entity.Promise
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.repository.StoredPhotoRepository
import proov.domain.s3.service.PhotoStorageService
import proov.domain.verification.entity.Verification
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
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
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
    @Autowired private val entityManager: EntityManager,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val events: ApplicationEventPublisher,
    @Autowired private val transactions: TransactionTemplate,
    @Autowired private val photoStorage: PhotoStorageService,
    @Autowired private val storedPhotos: StoredPhotoRepository,
) : IntegrationSpec() {
    @field:MockkSpyBean
    private lateinit var codeGenerator: InviteCodeGenerator

    private var userSequence = 0

    init {
        beforeTest {
            userSequence = 0
            clearMocks(codeGenerator)
        }

        context("모임 대표 이미지") {
            test("내 사진으로 모임을 만들고, 다른 회원 사진 또는 이미 연결된 사진이면 생성 전체를 취소한다") {
                val owner = createUser()
                val stranger = createUser()
                val photo = readyPhoto(owner)
                val strangerPhoto = readyPhoto(stranger)

                val created = create(owner, mapOf("name" to "사진 모임", "coverPhotoId" to photo))
                created.status shouldBe 201
                val groupId = data(created).id()
                val attached = storedPhotos.findById(photo).orElseThrow()
                attached.targetType shouldBe PhotoTargetType.ROOM_COVER
                attached.targetId shouldBe groupId

                assertError(create(owner, mapOf("name" to "다른 모임", "coverPhotoId" to strangerPhoto)), ErrorCode.RESOURCE_NOT_FOUND)
                assertError(create(owner, mapOf("name" to "또 다른 모임", "coverPhotoId" to photo)), ErrorCode.CONFLICT)
                groupRepository.count() shouldBe 1L
                storedPhotos.findById(strangerPhoto).orElseThrow().targetId shouldBe null
            }

            test("방장만 사진을 변경하며 실패하면 모임 정보와 기존 이미지가 유지된다") {
                val owner = createUser()
                val friend = createUser()
                val first = readyPhoto(owner)
                val second = readyPhoto(owner)
                val friendPhoto = readyPhoto(friend)
                val group = data(create(owner, mapOf("name" to "기존 모임", "capacity" to 3, "coverPhotoId" to first)))
                join(friend, group.code()).status shouldBe 200

                assertError(updateGroup(friend, group.id(), 2, mapOf("photoId" to friendPhoto)), ErrorCode.GROUP_OWNER_REQUIRED)
                assertError(updateGroup(owner, group.id(), 2, mapOf("photoId" to friendPhoto)), ErrorCode.RESOURCE_NOT_FOUND)
                groupRepository.findById(group.id()).orElseThrow().name shouldBe "기존 모임"
                groupRepository.findById(group.id()).orElseThrow().capacity shouldBe 3

                updateGroup(owner, group.id(), 3).status shouldBe 200
                storedPhotos.findById(first).orElseThrow().targetId shouldBe group.id()
                repeat(2) { updateGroup(owner, group.id(), 3, mapOf("photoId" to second)).status shouldBe 200 }
                storedPhotos.findById(first).orElseThrow().deleting shouldBe true
                storedPhotos.findById(second).orElseThrow().targetId shouldBe group.id()

                updateGroup(owner, group.id(), 3, mapOf("photoId" to null)).status shouldBe 200
                storedPhotos.findById(second).orElseThrow().deleting shouldBe true
                storedPhotos.findAttachments(PhotoTargetType.ROOM_COVER, listOf(group.id())).size shouldBe 0
                endGroup(owner, group.id()).status shouldBe 200
                assertError(updateGroup(owner, group.id(), 3, mapOf("photoId" to null)), ErrorCode.GROUP_CLOSED)
            }
        }

        context("모임 관리 권한과 기록") {
            test("생성자만 수정하고 종료할 수 있으며 최초 종료 시각을 유지한다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner, mapOf("name" to "스터디", "capacity" to 3)))
                join(friend, group.code()).status shouldBe 200

                assertError(updateGroup(friend, group.id(), 3), ErrorCode.GROUP_OWNER_REQUIRED)
                assertError(updateGroup(owner, group.id(), 1), ErrorCode.GROUP_CAPACITY_BELOW_MEMBER_COUNT)
                updateGroup(owner, group.id(), 2).status shouldBe 200
                groupRepository.findById(group.id()).get().name shouldBe "새 모임"
                assertError(endGroup(friend, group.id()), ErrorCode.GROUP_OWNER_REQUIRED)
                endGroup(owner, group.id()).status shouldBe 200
                val firstEnd = requireNotNull(groupRepository.findById(group.id()).get().endedAt)
                endGroup(owner, group.id()).status shouldBe 200
                groupRepository.findById(group.id()).get().endedAt shouldBe firstEnd
                memberRepository.countByGroupId(group.id()) shouldBe 2L
                assertError(updateGroup(owner, group.id(), 3), ErrorCode.GROUP_CLOSED)
            }

            test("내보내면 이전 코드는 누구도 사용할 수 없고 기존 참여와 다른 회원의 새 초대는 유지된다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner, mapOf("name" to "운동", "capacity" to 3)))
                val friendId = data(join(friend, group.code())).path("groupMemberId").asString()
                val ownerId = group.path("groupMemberId").asString()
                val friendRecords = createRecords(friendId)
                val ownerRecords = createRecords(ownerId)

                assertError(removeMember(friend, group.id(), ownerId), ErrorCode.GROUP_OWNER_REQUIRED)
                assertError(removeMember(owner, group.id(), ownerId), ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
                removeMember(owner, group.id(), friendId).status shouldBe 200
                recordsAreActive(friendRecords) shouldBe false
                recordsAreActive(ownerRecords) shouldBe true
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                val replacement = data(getInvitationCode(owner, group.id())).code()
                val newcomer = createUser()
                (replacement != group.code()) shouldBe true
                assertError(getInvitationPreview(newcomer, group.code()), ErrorCode.GROUP_NOT_FOUND)
                assertError(join(newcomer, group.code()), ErrorCode.GROUP_NOT_FOUND)
                assertError(join(friend, group.code()), ErrorCode.GROUP_NOT_FOUND)
                data(getInvitationPreview(newcomer, replacement)).id() shouldBe group.id()
                join(newcomer, replacement).status shouldBe 200
                memberRepository.findByGroupIdAndUserId(group.id(), owner)?.id shouldBe ownerId
            }

            test("내보낸 회원이 새 코드로 재가입하면 새 참여 ID를 받고 예전 기록은 복원되지 않는다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner, mapOf("name" to "운동", "capacity" to 2)))
                val formerMemberId = data(join(friend, group.code())).path("groupMemberId").asString()
                val oldRecords = createRecords(formerMemberId)
                removeMember(owner, group.id(), formerMemberId).status shouldBe 200

                val newCode = data(getInvitationCode(owner, group.id())).code()
                assertError(getInvitationPreview(friend, group.code()), ErrorCode.GROUP_NOT_FOUND)
                assertError(join(friend, group.code()), ErrorCode.GROUP_NOT_FOUND)
                data(getInvitationPreview(friend, newCode)).id() shouldBe group.id()

                val otherMember = createUser()
                join(otherMember, newCode).status shouldBe 200
                assertError(join(friend, newCode), ErrorCode.GROUP_FULL)
                removeMember(otherMember, group.id(), "me").status shouldBe 200

                val rejoined = data(join(friend, newCode))
                val newMemberId = rejoined.path("groupMemberId").asString()
                (newMemberId != formerMemberId) shouldBe true
                rejoined.path("role").asString() shouldBe GroupMemberRole.MEMBER.name
                data(join(friend, newCode)).path("groupMemberId").asString() shouldBe newMemberId
                memberRepository.findByGroupIdAndUserId(group.id(), friend)?.id shouldBe newMemberId
                memberRepository.findByGroupIdAndId(group.id(), formerMemberId) shouldBe null
                recordsAreActive(oldRecords) shouldBe false
            }

            test("내보내기 커밋을 기다리던 이전 코드 가입은 잠금이 풀린 뒤에도 모임을 찾지 못한다") {
                val owner = createUser()
                val friend = createUser()
                val newcomer = createUser()
                val group = data(create(owner))
                val memberId = data(join(friend, group.code())).path("groupMemberId").asString()

                Executors.newSingleThreadExecutor().use { executor ->
                    val pendingJoin = requireNotNull(transactions.execute {
                        removeMember(owner, group.id(), memberId).status shouldBe 200
                        val response = executor.submit(Callable { join(newcomer, group.code()) })
                        // 다른 연결의 가입 요청이 이 트랜잭션의 잠금을 기다리는 것을 확인한 뒤에만 커밋한다.
                        await().pollInSameThread().atMost(10, TimeUnit.SECONDS).until {
                            database.queryForObject(
                                """
                                    select exists (
                                        select 1 from pg_locks where not granted and locktype = 'transactionid'
                                          and transactionid = pg_current_xact_id()::xid
                                    )
                                """.trimIndent(),
                                Boolean::class.java,
                            ) == true
                        }
                        response
                    })

                    assertError(pendingJoin.get(10, TimeUnit.SECONDS), ErrorCode.GROUP_NOT_FOUND)
                    memberRepository.findByGroupIdAndUserId(group.id(), newcomer) shouldBe null
                }
            }

            test("새 코드가 세 번 충돌하면 내보내기를 롤백하고 성공한 재시도에서는 이전 코드를 영구 폐기한다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner))
                val friendId = data(join(friend, group.code())).path("groupMemberId").asString()
                val records = createRecords(friendId)
                database.update("delete from issued_group_invite_codes where code = ?", group.code())
                every { codeGenerator.generate() } returns group.code()

                assertError(removeMember(owner, group.id(), friendId), ErrorCode.SERVICE_UNAVAILABLE)
                data(getInvitationCode(owner, group.id())).code() shouldBe group.code()
                memberRepository.findByGroupIdAndUserId(group.id(), friend)?.id shouldBe friendId
                recordsAreActive(records) shouldBe true

                every { codeGenerator.generate() } returns "NEWCODE1"
                removeMember(owner, group.id(), friendId).status shouldBe 200
                data(getInvitationCode(owner, group.id())).code() shouldBe "NEWCODE1"
                every { codeGenerator.generate() } returnsMany listOf(group.code(), "NEWCODE2")
                data(create(owner)).code() shouldBe "NEWCODE2"
                assertError(getInvitationPreview(friend, group.code()), ErrorCode.GROUP_NOT_FOUND)
            }

            test("다른 모임의 참여 ID로 내보낼 수 없고 모임장은 나갈 수 없다") {
                val owner = createUser()
                val other = createUser()
                val group = data(create(owner))
                val otherGroup = data(create(other))

                assertError(removeMember(owner, group.id(), otherGroup.path("groupMemberId").asString()), ErrorCode.RESOURCE_NOT_FOUND)
                assertError(removeMember(owner, group.id(), "me"), ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
                assertError(removeMember(other, group.id(), "me"), ErrorCode.GROUP_ACCESS_DENIED)
            }

            test("나가기 전 공약과 인증에 받은 응원을 각각 한 번 세고 이 모임의 내 기록만 지운다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner))
                val otherGroup = data(create(owner))
                val friendId = data(join(friend, group.code())).path("groupMemberId").asString()
                val otherFriendId = data(join(friend, otherGroup.code())).path("groupMemberId").asString()
                val ownRecords = createRecords(friendId)
                val ownerRecords = createRecords(group.path("groupMemberId").asString())
                val otherRecords = createRecords(otherGroup.path("groupMemberId").asString())
                val sentHere = sendCheer(friend, ownerRecords.first)
                val sentElsewhere = sendCheer(friend, otherRecords.first)
                val receivedForPromise = sendCheer(owner, ownRecords.first)
                val receivedForVerification = sendVerificationCheer(owner, ownRecords.second)
                val receivedElsewhere = sendCheer(owner, createRecords(otherFriendId).first)
                val removedCheer = sendCheer(owner, ownRecords.first)
                database.update("update cheers set deleted_at = current_timestamp where id = ?", removedCheer)

                val preview = data(mockMvc.get("/api/v1/groups/{id}/members/me/leave-preview", group.id()) {
                    with(jwt().jwt { it.subject(friend) })
                }.andReturn().response)
                preview.path("promiseCount").asLong() shouldBe 1L
                preview.path("verificationCount").asLong() shouldBe 1L
                preview.path("sentCheerCount").asLong() shouldBe 1L
                preview.path("receivedCheerCount").asLong() shouldBe 2L

                removeMember(friend, group.id(), "me").status shouldBe 200
                recordsAreActive(ownRecords) shouldBe false
                recordsAreActive(ownerRecords) shouldBe true
                isActiveCheer(sentHere) shouldBe false
                isActiveCheer(sentElsewhere) shouldBe true
                isActiveCheer(receivedForPromise) shouldBe false
                isActiveCheer(receivedForVerification) shouldBe false
                isActiveCheer(receivedElsewhere) shouldBe true
                join(friend, group.code()).status shouldBe 200
                recordsAreActive(ownRecords) shouldBe false
            }

            test("처리 중인 공약이 있으면 나가기는 기록을 보존하고 나중에 다시 요청할 수 있다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner))
                val memberId = data(join(friend, group.code())).path("groupMemberId").asString()
                val records = createRecords(memberId)

                Executors.newSingleThreadExecutor().use { executor ->
                    transactions.executeWithoutResult {
                        entityManager.createNativeQuery("select id from promises where id = :id for update")
                            .setParameter("id", records.first)
                            .singleResult
                        val response = executor.submit(Callable { removeMember(friend, group.id(), "me") })
                        assertError(response.get(10, TimeUnit.SECONDS), ErrorCode.GROUP_MEMBER_RECORDS_BUSY)
                    }
                }
                recordsAreActive(records) shouldBe true
                memberRepository.findByGroupIdAndUserId(group.id(), friend)?.id shouldBe memberId
                removeMember(friend, group.id(), "me").status shouldBe 200
                recordsAreActive(records) shouldBe false
            }

            test("초대받은 일반 회원은 자신의 참여만 종료한다") {
                val owner = createUser()
                val friend = createUser()
                val group = data(create(owner, mapOf("name" to "운동", "capacity" to 2)))
                join(friend, group.code()).status shouldBe 200

                removeMember(friend, group.id(), "me").status shouldBe 200
                memberRepository.countByGroupId(group.id()) shouldBe 1L
                memberRepository.findByGroupIdAndUserId(group.id(), friend) shouldBe null
            }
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
                data(response).path("name").asString() shouldBe "루 부"
                groupRepository.findAll().single().name shouldBe "루 부"
            }

            test("공백을 정리한 이름을 기준으로 15자 제한을 검사한다") {
                val firstWord = "가".repeat(7)
                val lastWord = "나".repeat(7)
                val response = create(
                    createUser(),
                    mapOf("name" to "  " + firstWord + " ".repeat(20) + lastWord + "  "),
                )

                response.status shouldBe 201
                data(response).path("name").asString() shouldBe firstWord + " " + lastWord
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

            test("모임과 방장 참여를 저장하고 13자리 IDX와 초대 코드를 반환한다") {
                val response = create(
                    createUser(),
                    createGroupRequestFixture(),
                )
                val createdGroup = data(response)

                response.status shouldBe 201
                TSID.isValid(createdGroup.path("groupId").asString()) shouldBe true
                TSID.isValid(createdGroup.path("groupMemberId").asString()) shouldBe true
                createdGroup.path("role").asString() shouldBe GroupMemberRole.OWNER.name
                createdGroup.path("inviteCode").asString().length shouldBe 8
                memberRepository.countByGroupId(createdGroup.path("groupId").asString()) shouldBe 1L
            }

            test("정원을 생략하면 방장을 포함해 한 명으로 생성한다") {
                data(
                    create(
                        createUser(),
                        mapOf("name" to "한 명 모임"),
                    ),
                ).path("capacity").asInt() shouldBe 1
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
            test("초대 코드로 참여하며 MEMBER 역할을 받는다") {
                val owner = createUser()
                val member = createUser()
                val group = data(create(owner))

                val response = join(
                    member,
                    group.code(),
                )

                response.status shouldBe 200
                data(response).path("role").asString() shouldBe "MEMBER"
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

    private fun isActiveCheer(
        id: String,
    ): Boolean {
        return database.queryForObject("select deleted_at is null from cheers where id = ?", Boolean::class.java, id) == true
    }

    private fun sendCheer(
        senderId: String,
        promiseId: String,
    ): String {
        return requireNotNull(transactions.execute {
            val cheer = Cheer.createForPromise(senderId, promiseId, CheerType.CHEER_UP)
            entityManager.persist(cheer)
            cheer.id
        })
    }

    private fun sendVerificationCheer(
        senderId: String,
        verificationId: String,
    ): String {
        return requireNotNull(transactions.execute {
            val verification = entityManager.find(Verification::class.java, verificationId)
            val cheer = Cheer.createForVerification(senderId, verification, CheerType.CHEER_UP)
            entityManager.persist(cheer)
            cheer.id
        })
    }

    private fun createRecords(
        memberId: String,
    ): Pair<String, String> {
        return requireNotNull(transactions.execute {
            val today = LocalDate.of(2026, 12, 10)
            val promise = Promise.create(memberId, "걷기", 3, 1, today, today.plusWeeks(4), today)
            entityManager.persist(promise)
            val verification = Verification.create(promise.id, "오늘의 운동 목표를 모두 완료했습니다.", Instant.parse("2026-12-10T00:00:00Z"))
            entityManager.persist(verification)
            promise.id to verification.id
        })
    }

    private fun recordsAreActive(
        records: Pair<String, String>,
    ): Boolean {
        val promiseActive = database.queryForObject("select deleted_at is null from promises where id = ?", Boolean::class.java, records.first)
        val verificationActive = database.queryForObject("select deleted_at is null from verifications where id = ?", Boolean::class.java, records.second)
        promiseActive shouldBe verificationActive

        return promiseActive == true
    }

    private fun readyPhoto(
        ownerId: String,
    ): UUID {
        val photo = photoStorage.reserve(ownerId)
        photoStorage.markUploaded(ownerId, photo)

        return photo
    }

    private fun updateGroup(
        userId: String,
        groupId: String,
        capacity: Int,
        coverPhoto: Map<String, UUID?>? = null,
    ): MockHttpServletResponse {
        val request = mutableMapOf<String, Any>("name" to "새  모임", "capacity" to capacity)
        if (coverPhoto != null) request["coverPhoto"] = coverPhoto

        return mockMvc.put("/api/v1/groups/$groupId") {
            with(jwt().jwt { it.subject(userId) })
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun endGroup(
        userId: String,
        groupId: String,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/groups/$groupId/end") {
            with(jwt().jwt { it.subject(userId) })
        }.andReturn().response
    }

    private fun removeMember(
        userId: String,
        groupId: String,
        memberId: String,
    ): MockHttpServletResponse {
        return mockMvc.delete("/api/v1/groups/$groupId/members/$memberId") {
            with(jwt().jwt { it.subject(userId) })
        }.andReturn().response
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
        return postCode("/api/v1/groups/invitations/check", userId, inviteCode)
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
