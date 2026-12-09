package proov.domain.promise

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import proov.domain.promise.entity.Promise
import java.time.LocalDate

class PromiseScheduleTest :
    FunSpec({
        val today = LocalDate.of(2026, 1, 1)
        val memberId = "0000000000001"

        fun create(
            weeklyDays: Int,
            start: LocalDate,
            durationDays: Int,
            dailyCount: Int = 1,
        ): Promise {
            return Promise.create(
                memberId,
                "책 읽기",
                weeklyDays,
                dailyCount,
                start,
                start.plusDays(durationDays - 1L),
                today,
            )
        }

        test("종료일을 직접 정하지 않으면 첫 주 보정 후에도 기본 공약 기간은 4주다") {
            val friday = LocalDate.of(2026, 1, 2)
            val promise = Promise.create(
                memberId,
                "책 읽기",
                4,
                1,
                startsOn = friday,
                today = today,
            )
            promise.startsOn shouldBe LocalDate.of(2026, 1, 5)
            promise.endsOn shouldBe LocalDate.of(2026, 2, 1)
        }

        test("하루 여러 번 인증하는 공약은 일요일에 시작해도 선택한 날짜를 유지한다") {
            val sunday = LocalDate.of(2026, 1, 4)
            val promise = create(
                7,
                sunday,
                3,
                dailyCount = 2,
            )
            promise.startsOn shouldBe sunday
            promise.endsOn shouldBe sunday.plusDays(2)
        }

        test("주간 공약은 첫 주에 목표 일수가 남았으면 선택한 날짜에 시작한다") {
            val friday = LocalDate.of(2026, 1, 2)
            val promise = create(
                3,
                friday,
                7,
                dailyCount = 2,
            )
            promise.startsOn shouldBe friday
            promise.endsOn shouldBe friday.plusDays(6)
        }

        test("첫 주에 목표 일수가 부족하면 선택한 시작일부터 종료일까지 같은 일수만큼 옮긴다") {
            val latestSelectableDate = today.plusDays(30) // 1월 31일 토요일
            val promise = create(4, latestSelectableDate, 14)
            promise.startsOn shouldBe LocalDate.of(2026, 2, 2)
            promise.endsOn shouldBe LocalDate.of(2026, 2, 15)
            // 보정한 날짜가 선택 가능 범위를 넘어도 제목은 수정할 수 있다.
            promise.revise(memberId, "수정한 제목", 4, 1, promise.startsOn, promise.endsOn, today)
            promise.startsOn shouldBe LocalDate.of(2026, 2, 2)
        }

        test("새로 선택한 시작일은 오늘부터 30일 뒤까지 허용한다") {
            create(7, today, 3).startsOn shouldBe today
            create(
                7,
                today.plusDays(30),
                3,
            ).startsOn shouldBe today.plusDays(30)
            shouldThrow<IllegalArgumentException> {
                create(
                    7,
                    today.minusDays(1),
                    3,
                )
            }
            shouldThrow<IllegalArgumentException> {
                create(
                    7,
                    today.plusDays(31),
                    3,
                )
            }
        }

        test("공약은 양 끝 날짜를 포함해 매일 최소 3일, 주간 최소 7일, 최대 84일이다") {
            val monday = LocalDate.of(2026, 1, 5)
            for ((weeklyDays, minimum) in listOf(
                7 to 3,
                1 to 7,
                6 to 7,
            )) {
                create(weeklyDays, monday, minimum).endsOn shouldBe monday.plusDays(minimum - 1L)
                create(weeklyDays, monday, 84).endsOn shouldBe monday.plusDays(83)
                shouldThrow<IllegalArgumentException> {
                    create(
                        weeklyDays,
                        monday,
                        minimum - 1,
                    )
                }
                shouldThrow<IllegalArgumentException> {
                    create(weeklyDays, monday, 85)
                }
            }
        }

        test("주간 목표 일수와 하루 인증 횟수의 범위를 확인한다") {
            shouldThrow<IllegalArgumentException> {
                create(0, today, 7)
            }
            shouldThrow<IllegalArgumentException> {
                create(8, today, 7)
            }
            shouldThrow<IllegalArgumentException> {
                create(
                    7,
                    today,
                    7,
                    dailyCount = 0,
                )
            }
        }

        test("시작 당일 주간 목표를 바꾸더라도 오늘까지 시작한 공약은 다음 주로 미루지 않는다") {
            val promise = create(7, today, 14)
            promise.revise(memberId, "새 주간 목표", 5, 1, today, promise.endsOn, today)
            promise.startsOn shouldBe today
            promise.endsOn shouldBe today.plusDays(13)
        }

        test("진행 중인 공약은 첫 주를 다시 보정하지 않고 수정하며 다른 과거 날짜로 옮길 수 없다") {
            val promise = create(7, today, 14)
            val nextWeek = today.plusWeeks(1)
            shouldThrow<IllegalArgumentException> {
                promise.revise(
                    memberId,
                    "다른 시작일",
                    5,
                    2,
                    today.plusDays(1),
                    promise.endsOn,
                    nextWeek,
                )
            }
            promise.revisionCount shouldBe 0
            promise.title shouldBe "책 읽기"
            promise.revise(memberId, "새 주간 목표", 5, 2, promise.startsOn, promise.endsOn, nextWeek)
            promise.startsOn shouldBe today
            promise.weeklyTargetDays shouldBe 5
            promise.revisionCount shouldBe 1
        }

        test("세 번의 공약 수정 이후 네 번째 변경은 적용하지 않는다") {
            val promise = create(7, today, 7)
            for (count in 1..3) {
                promise.revise(
                    memberId,
                    "수정 $count",
                    7,
                    count,
                    promise.startsOn,
                    promise.endsOn,
                    today,
                )
                promise.revisionCount shouldBe count
            }
            shouldThrow<IllegalStateException> {
                promise.revise(memberId, "네 번째 수정", 7, 4, promise.startsOn, promise.endsOn, today)
            }
            promise.title shouldBe "수정 3"
            promise.dailyTargetCount shouldBe 3
            promise.revisionCount shouldBe 3
        }
    })
