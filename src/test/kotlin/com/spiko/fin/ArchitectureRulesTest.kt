package com.spiko.fin

import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.junit.AnalyzeClasses
import com.tngtech.archunit.junit.ArchTest
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.CompositeArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Automated architecture guardrails enforced on every `./gradlew check` run:
 * 1. Hexagonal boundary purity: domain layer has zero Spring, JPA, or adapter dependencies.
 * 2. Application services never depend directly on adapter implementations.
 * 3. Centralized financial rounding: no production class outside FinancialRounding may use
 *    RoundingMode or BigDecimal.setScale(...) directly.
 * 4. Cross-module isolation: business modules never reach into another module's adapters,
 *    application services, or output ports.
 */
@AnalyzeClasses(
    packages = ["com.spiko.fin"],
    importOptions = [ImportOption.DoNotIncludeTests::class],
)
class ArchitectureRulesTest {
    @ArchTest
    val domainMustNotDependOnFrameworkOrAdapters: ArchRule =
        noClasses()
            .that()
            .resideInAPackage("..domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework..",
                "jakarta.persistence..",
                "org.hibernate..",
                "..adapter..",
            ).allowEmptyShould(true)
            .because("Domain layer must stay framework-agnostic per Hexagonal Architecture and DIP.")

    @ArchTest
    val applicationMustNotDependOnAdapters: ArchRule =
        noClasses()
            .that()
            .resideInAPackage("..application..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..adapter..")
            .allowEmptyShould(true)
            .because("Application use cases must depend only on ports and domain, never concrete adapters.")

    @ArchTest
    val roundingModeMustBeCentralizedInFinancialRounding: ArchRule =
        noClasses()
            .that()
            .resideOutsideOfPackage("com.spiko.fin.shared.domain")
            .or()
            .haveSimpleNameNotContaining("FinancialRounding")
            .should()
            .dependOnClassesThat()
            .areAssignableTo(RoundingMode::class.java)
            .allowEmptyShould(true)
            .because("All financial rounding rules must be centralized in shared.domain.FinancialRounding.")

    @ArchTest
    val bigDecimalSetScaleMustBeCentralizedInFinancialRounding: ArchRule =
        noClasses()
            .that()
            .haveNameNotMatching("com\\.spiko\\.fin\\.shared\\.domain\\.FinancialRounding.*")
            .should()
            .callMethodWhere(
                com.tngtech.archunit.core.domain.JavaCall.Predicates
                    .target(
                        com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner(
                            com.tngtech.archunit.core.domain.JavaClass.Predicates
                                .assignableTo(BigDecimal::class.java),
                        ),
                    ).and(
                        com.tngtech.archunit.core.domain.JavaCall.Predicates.target(
                            com.tngtech.archunit.core.domain.properties.HasName.Predicates
                                .name("setScale"),
                        ),
                    ),
            ).allowEmptyShould(true)
            .because("Direct BigDecimal.setScale() is forbidden outside FinancialRounding to prevent rounding drift.")

    @ArchTest
    val businessModulesMustNotDependOnOtherModuleInternals: ArchRule =
        CompositeArchRule
            .of(moduleIsolationRule("auth"))
            .and(moduleIsolationRule("ledger"))
            .and(moduleIsolationRule("account"))
            .and(moduleIsolationRule("product"))
            .and(moduleIsolationRule("portfolio"))
            .and(moduleIsolationRule("order"))

    private fun moduleIsolationRule(module: String): ArchRule {
        val otherInternalPackages =
            BUSINESS_MODULES
                .filter { it != module }
                .flatMap { other ->
                    listOf(
                        "com.spiko.fin.$other.adapter..",
                        "com.spiko.fin.$other.application.service..",
                        "com.spiko.fin.$other.application.port.out..",
                    )
                }.toTypedArray()

        return noClasses()
            .that()
            .resideInAPackage("com.spiko.fin.$module..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(*otherInternalPackages)
            .allowEmptyShould(true)
            .because(
                "Business module '$module' may only communicate with other modules via their " +
                    "application.port.in or domain contracts, never adapters, services, or output ports.",
            )
    }

    companion object {
        private val BUSINESS_MODULES = listOf("auth", "ledger", "account", "product", "portfolio", "order")
    }
}
