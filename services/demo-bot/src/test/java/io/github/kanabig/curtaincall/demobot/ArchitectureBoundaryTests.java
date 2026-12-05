package io.github.kanabig.curtaincall.demobot;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 봇은 서비스 DB, Kafka, 내부 API에 닿지 않는다. 일반 사용자와 같은 gateway 공개 API만 쓴다. */
@AnalyzeClasses(packagesOf = DemoBotApplication.class, importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureBoundaryTests {

    @ArchTest
    static final ArchRule NO_DATABASE_OR_BROKER = noClasses()
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "java.sql..",
                    "javax.sql..",
                    "jakarta.persistence..",
                    "org.springframework.jdbc..",
                    "org.springframework.data..",
                    "org.springframework.kafka..",
                    "org.apache.kafka..",
                    "io.github.kanabig.curtaincall.outbox..");

    @Test
    @DisplayName("소스에 /internal 경로가 없다")
    void noInternalPaths() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
            assertThat(files.filter(Files::isRegularFile)
                            .filter(f -> !f.toString().endsWith(".yml")))
                    .allSatisfy(file -> assertThat(Files.readString(file)).doesNotContain("/internal"));
        }
    }
}
