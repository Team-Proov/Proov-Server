package proov.domain.user.entity

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import proov.domain.user.enums.SocialProvider
import proov.domain.user.model.UserNickname
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class UserNicknameTest : FunSpec({
    test("회원 생성 시 표시명과 중복 키는 같은 닉네임에서 결정한다") {
        val member = User(SocialProvider.KAKAO, "social-user", UserNickname.of("  Ａ   회원  "))
        member.nickname shouldBe "Ａ 회원"
        member.nicknameKey shouldBe "a 회원"
    }

    test("서비스를 거치지 않고 생성해도 닉네임 정책을 적용한다") {
        shouldThrow<CustomException> {
            User.create(SocialProvider.KAKAO, "social-user", "공부😀")
        }.errorCode shouldBe ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED
    }

    test("다른 중복 키를 지정하여 회원을 생성할 수 없다") {
        shouldThrow<IllegalArgumentException> {
            User.create(SocialProvider.KAKAO, "social-user", "회원", "다른키")
        }
    }
})
