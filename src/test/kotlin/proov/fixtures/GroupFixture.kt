package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import proov.domain.group.dto.request.CreateGroupRequest

private val groupFixtureMonkey = FixtureMonkey.builder().plugin(KotlinPlugin()).defaultNotNull(true).build()

fun createGroupRequestFixture(
    name: String = "함께 실천",
    capacity: Int = 10,
): CreateGroupRequest {
    return groupFixtureMonkey.giveMeKotlinBuilder<CreateGroupRequest>()
        .setExp(
            CreateGroupRequest::name,
            name,
        )
        .setExp(
            CreateGroupRequest::capacity,
            capacity,
        )
        .sample()
}
