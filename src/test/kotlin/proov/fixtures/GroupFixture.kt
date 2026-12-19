package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import proov.domain.group.dto.request.CreateGroupRequest
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole

private val groupFixtureMonkey = FixtureMonkey.builder().plugin(KotlinPlugin()).defaultNotNull(true).build()

fun createGroupRequestFixture(
    name: String = "함께 실천",
    capacity: Int = 10,
    coverPhotoId: String? = null,
): CreateGroupRequest {
    return groupFixtureMonkey.giveMeKotlinBuilder<CreateGroupRequest>()
        .setExp(CreateGroupRequest::name, name)
        .setExp(CreateGroupRequest::capacity, capacity)
        .setExp(CreateGroupRequest::coverPhotoId, coverPhotoId)
        .sample()
}

fun groupFixture(
    inviteCode: String,
    name: String = "책 읽는 모임",
    capacity: Int = 10,
): Group {
    return Group.create(name, inviteCode, capacity)
}

fun groupMemberFixture(
    groupId: String,
    userId: String,
): GroupMember {
    return GroupMember.create(groupId, userId)
}

fun ownerGroupMemberFixture(
    groupId: String,
    userId: String,
): GroupMember {
    return GroupMember.create(groupId, userId, GroupMemberRole.OWNER)
}

// API로 만든 모임에서 테스트가 이어서 쓰는 값이다.
data class GroupFixture(
    val groupId: String,
    val inviteCode: String,
    val ownerGroupMemberId: String,
)
