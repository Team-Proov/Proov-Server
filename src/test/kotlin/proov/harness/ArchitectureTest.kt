package proov.harness

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import io.kotest.core.spec.style.FunSpec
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
    })
