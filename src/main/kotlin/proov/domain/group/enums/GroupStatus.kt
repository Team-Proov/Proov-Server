package proov.domain.group.enums

// 모임 목록의 탭을 고르는 조회 조건이다. 따로 저장하지 않고 모임의 종료 일시가 있는지로 판정한다.
enum class GroupStatus {
    ONGOING,
    ENDED,
}
