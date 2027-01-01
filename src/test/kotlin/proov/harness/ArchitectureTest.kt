package proov.harness

import com.querydsl.core.annotations.QueryProjection
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage
import com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameContaining
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.persistence.ManyToMany
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToMany
import jakarta.persistence.OneToOne

class ArchitectureTest :
    FunSpec({
        val productionClasses by lazy {
            ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("proov")
        }

        test("컨트롤러와 파사드는 저장소를 직접 참조하지 않는다") {
            noClasses().that().resideInAnyPackage("proov.domain..controller..", "proov.domain..facade..")
                .should().dependOnClassesThat().resideInAPackage("proov.domain..repository..")
                .check(productionClasses)
        }

        test("DTO와 정책은 서비스나 파사드, 저장소를 직접 호출하지 않는다") {
            val valueTypes = noClasses().that().resideInAnyPackage("proov.domain..dto..", "proov.domain..policy..")
            valueTypes.should().dependOnClassesThat().resideInAnyPackage("proov.domain..service..", "proov.domain..facade..")
                .check(productionClasses)

            // 기존 저장소 패키지의 조회 값 타입(InviteCodeInfo)은 허용하고 저장소 자체의 참조를 막는다.
            val repositories = resideInAPackage("proov.domain..repository..").and(simpleNameContaining("Repository"))
            valueTypes.should().dependOnClassesThat(repositories).check(productionClasses)
        }

        test("Querydsl 생성자 조회는 dto.projection 패키지의 Projection으로 받는다") {
            val projections = productionClasses.filter { type ->
                type.constructors.any { it.isAnnotatedWith(QueryProjection::class.java) }
            }
            projections.shouldNotBeEmpty()

            withClue("DB 조회 모델을 계산 결과나 API 응답과 구분한다") {
                projections.filterNot { it.packageName.endsWith(".dto.projection") && it.simpleName.endsWith("Projection") }
                    .map { it.name } shouldBe emptyList()
            }
        }

        test("설정을 제외한 전역 패키지는 도메인 구현에 의존하지 않는다") {
            noClasses().that().resideInAPackage("proov.global..")
                .and().resideOutsideOfPackage("proov.global.config..")
                .should().dependOnClassesThat().resideInAPackage("proov.domain..")
                .check(productionClasses)
        }

        test("엔티티 관계는 ID로 참조한다") {
            val relations = listOf(
                ManyToOne::class,
                OneToMany::class,
                OneToOne::class,
                ManyToMany::class,
            )
            for (relation in relations) {
                noFields().should().beAnnotatedWith(relation.java).check(productionClasses)
                noMethods().should().beAnnotatedWith(relation.java).check(productionClasses)
            }
        }

        test("도메인의 컨트롤러, 파사드, 서비스는 조회 전용 클래스를 따로 두지 않는다") {
            noClasses().that().resideInAPackage("proov.domain..")
                .should().haveNameMatching(".*Query(Controller|Facade|Service)")
                .check(productionClasses)
        }

        // 등록된 빈은 JPAQueryFactory이고 JPAExpressions, JPAQuery도 직접 쓸 수 있어 querydsl-jpa 패키지 전체를 막는다.
        // Q 타입과 @QueryProjection 생성 클래스는 com.querydsl.core만 참조해 이 검사에 걸리지 않는다.
        test("Querydsl 조회 구현은 RepositoryCustomImpl로 이름 짓는다") {
            noClasses().that().resideInAPackage("proov.domain..")
                .and().haveSimpleNameNotEndingWith("RepositoryCustomImpl")
                .should().dependOnClassesThat().resideInAPackage("com.querydsl.jpa..")
                .check(productionClasses)
        }

        test("컨트롤러 태그는 이름마다 설명이 하나이고 서로 다른 태그는 설명이 겹치지 않는다") {
            val tags = productionClasses.filter { it.isAnnotatedWith(Tag::class.java) }
                .map { it.getAnnotationOfType(Tag::class.java) }
            val descriptionsByName = tags.groupBy({ it.name }, { it.description }).mapValues { it.value.toSet() }
            val namesByDescription = tags.groupBy({ it.description }, { it.name }).mapValues { it.value.toSet() }

            withClue("같은 태그 이름에 설명이 여러 개다") {
                descriptionsByName.filterValues { it.size > 1 } shouldBe emptyMap()
            }
            withClue("서로 다른 태그가 같은 설명을 쓴다") {
                namesByDescription.filterValues { it.size > 1 } shouldBe emptyMap()
            }
        }
    })
