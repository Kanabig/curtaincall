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

    /** 결과 집계용 읽기 조회만 /internal을 쓴다. gateway는 이 경로를 열지 않는다(404). */
    private static final String RESULT_CLIENT = "ResultRecordsClient.java";

    @ArchTest
    static final ArchRule ONLY_COLLECTOR_USES_INTERNAL_CLIENT = noClasses()
            .that()
            .doNotHaveSimpleName("ResultCollector")
            .and()
            .doNotHaveSimpleName("ResultRecordsClient")
            .should()
            .dependOnClassesThat()
            .haveSimpleName("ResultRecordsClient");

    @Test
    @DisplayName("/internal 경로는 결과 조회 클라이언트의 읽기 경로 두 개뿐이다")
    void internalPathsOnlyInResultClient() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
            assertThat(files.filter(Files::isRegularFile)
                            .filter(f -> !f.toString().endsWith(".yml"))
                            .filter(f -> !f.getFileName().toString().equals(RESULT_CLIENT)))
                    .allSatisfy(file -> assertThat(Files.readString(file)).doesNotContain("/internal"));
        }
        String client =
                Files.readString(Path.of("src/main/java/io/github/kanabig/curtaincall/round/client/" + RESULT_CLIENT));
        assertThat(client.split("/internal", -1).length - 1).isGreaterThanOrEqualTo(2);
        assertThat(client)
                .contains("/internal/sessions/\" + sessionId + \"/result-records")
                .contains("/internal/sessions/\" + sessionId + \"/queue-entries")
                .doesNotContain("POST")
                .doesNotContain("DELETE");
    }
}
