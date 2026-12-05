package io.github.kanabig.curtaincall.round;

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

/** round는 자기 DB(round_db)만 갖는다. 다른 서비스의 DB·Kafka·내부 API에 닿지 않고, 일반 사용자와 같은 gateway 공개 API만 쓴다. */
@AnalyzeClasses(packagesOf = RoundApplication.class, importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureBoundaryTests {

    @ArchTest
    static final ArchRule NO_BROKER_OR_JPA = noClasses()
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "jakarta.persistence..",
                    "org.springframework.data..",
                    "org.springframework.kafka..",
                    "org.apache.kafka..",
                    "io.github.kanabig.curtaincall.outbox..");

    @Test
    @DisplayName("접속 정보가 자기 스키마(round_db)만 가리킨다")
    void ownSchemaOnly() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
            assertThat(files.filter(Files::isRegularFile)
                            .filter(f -> f.toString().endsWith(".java")
                                    || f.toString().endsWith(".sql")))
                    .allSatisfy(file -> assertThat(Files.readString(file))
                            .doesNotContainPattern("(user|event|queue|reservation|payment)_db"));
        }
    }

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
