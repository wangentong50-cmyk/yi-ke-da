package com.example.ykdsummer.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Executable dependency boundaries for the modular-monolith migration.
 *
 * <p>These rules deliberately describe boundaries that are true today. More restrictive
 * application/infrastructure rules will be added only after the corresponding ports exist.</p>
 */
@AnalyzeClasses(
        packages = "com.example.ykdsummer",
        importOptions = {ImportOption.DoNotIncludeTests.class,ModularArchitectureTest.ExcludeCustomBuildTestOutput.class}
)
class ModularArchitectureTest {
    /** ArchUnit's standard Maven path assumes target/test-classes; immutable runtime builds use a nested target. */
    public static class ExcludeCustomBuildTestOutput implements ImportOption {
        @Override public boolean includes(com.tngtech.archunit.core.importer.Location location) {
            return !location.contains("/test-classes/");
        }
    }

    @ArchTest
    static final ArchRule FASHION_DOMAIN_STAYS_FRAMEWORK_AND_ADAPTER_INDEPENDENT = noClasses()
            .that().resideInAPackage("..fashion.domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..",
                    "jakarta..",
                    "..admin..",
                    "..ai..",
                    "..bot..",
                    "..persistence..",
                    "..reminder..",
                    "..storage..",
                    "..weather..",
                    "..fashion.application..",
                    "..fashion.identity..",
                    "..fashion.persistence..",
                    "..fashion.runtime..",
                    "..fashion.tool..")
            .because("domain facts and policies must remain usable without Spring, channels, or infrastructure");

    @ArchTest
    static final ArchRule FASHION_APPLICATION_DOES_NOT_DEPEND_ON_CHANNELS_OR_TOOLS = noClasses()
            .that().resideInAPackage("..fashion.application..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..admin..",
                    "..bot..",
                    "..fashion.tool..")
            .because("application use cases may be called by adapters, but must not call their entry points");

    @ArchTest
    static final ArchRule STATE_MACHINES_STAY_FREE_OF_SPRING = noClasses()
            .that().haveSimpleNameEndingWith("StateMachine")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..")
            .because("state transitions should be deterministic and testable without a Spring context");
}
