package com.spiko.fin

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaCall
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.properties.HasName
import com.tngtech.archunit.core.domain.properties.HasOwner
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
 * 4. Cross-module isolation: business modules may only depend on other business modules'
 *    `application.port.in` or `domain` contracts (strict allowlist).
 * 5. Shared kernel purity: `shared.domain` never depends on business modules.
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
                JavaCall.Predicates
                    .target(
                        HasOwner.Predicates.With.owner(
                            JavaClass.Predicates.assignableTo(BigDecimal::class.java),
                        ),
                    ).and(
                        JavaCall.Predicates.target(
                            HasName.Predicates.name("setScale"),
                        ),
                    ),
            ).allowEmptyShould(true)
            .because("Direct BigDecimal.setScale() is forbidden outside FinancialRounding to prevent rounding drift.")

    @ArchTest
    val businessModulesMustOnlyDependOnOtherModulesPublicContracts: ArchRule =
        BUSINESS_MODULES
            .map(::moduleIsolationRule)
            .reduce { acc, rule -> CompositeArchRule.of(acc).and(rule) }

    @ArchTest
    val sharedDomainMustNotDependOnBusinessModules: ArchRule =
        noClasses()
            .that()
            .resideInAPackage("com.spiko.fin.shared.domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(*BUSINESS_MODULES.map { "com.spiko.fin.$it.." }.toTypedArray())
            .allowEmptyShould(true)
            .because("Shared domain kernel must remain independent of business modules.")

    private fun moduleIsolationRule(module: String): ArchRule {
        val otherModules = BUSINESS_MODULES.filter { it != module }
        val forbiddenTarget =
            object : DescribedPredicate<JavaClass>("reside in another module's internal packages") {
                override fun test(input: JavaClass): Boolean {
                    val pkg = input.packageName
                    return otherModules.any { other ->
                        val base = "com.spiko.fin.$other"
                        val inOtherModule = pkg == base || pkg.startsWith("$base.")
                        val isAllowedContract =
                            pkg == "$base.application.port.in" ||
                                pkg.startsWith("$base.application.port.in.") ||
                                pkg == "$base.domain" ||
                                pkg.startsWith("$base.domain.")
                        inOtherModule && !isAllowedContract
                    }
                }
            }

        return noClasses()
            .that()
            .resideInAPackage("com.spiko.fin.$module..")
            .should()
            .dependOnClassesThat(forbiddenTarget)
            .allowEmptyShould(true)
            .because(
                "Business module '$module' may only communicate with other modules via their " +
                    "application.port.in or domain contracts.",
            )
    }

    companion object {
        private val BUSINESS_MODULES = listOf("auth", "ledger", "account", "product", "portfolio", "order")
    }
}
