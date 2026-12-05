package io.github.kanabig.curtaincall.event.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.FakeKopisServer;
import io.github.kanabig.curtaincall.event.scheduler.FixtureBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** EVT-2: fixture-dir로 지정한 디렉터리(공연 1건 PF305720과 그 공연장만)의 응답 파일로 적재한다. 기본 위치(3건)와 건수로 구분된다. */
@SpringBootTest(properties = {"curtaincall.kopis.scheduler.enabled=false", "curtaincall.kopis.bootstrap=true"})
class FixtureDirTests extends EventIntegrationTest {

    static final Path DIR = createDir();

    @DynamicPropertySource
    static void dir(DynamicPropertyRegistry registry) {
        registry.add("curtaincall.kopis.fixture-dir", DIR::toString);
    }

    @Autowired
    FixtureBootstrap bootstrap;

    @Test
    @DisplayName("지정한 디렉터리의 응답 파일로 공연과 시설이 들어간다(스킴 없는 경로)")
    void loadsFromDirectory() {
        bootstrap.run(null);

        assertThat(jdbc.queryForList("SELECT mt20id FROM performance", String.class))
                .containsExactly("PF305720");
        assertThat(jdbc.queryForList("SELECT mt10id FROM venue", String.class)).containsExactly("FC002228");
    }

    private static Path createDir() {
        try {
            Path dir = Files.createTempDirectory("kopis-fixture");
            write(dir, "pblprfr-list.xml", listWith("PF305720"));
            write(dir, "pblprfr-PF305720.xml", FakeKopisServer.fixture("pblprfr-PF305720.xml"));
            write(dir, "prfplc-FC002228.xml", FakeKopisServer.fixture("prfplc-FC002228.xml"));
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String listWith(String id) {
        String all = FakeKopisServer.fixture("pblprfr-list.xml");
        int start = all.indexOf("<db><mt20id>" + id);
        int end = all.indexOf("</db>", start) + "</db>".length();
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><dbs>" + all.substring(start, end) + "</dbs>";
    }

    private static void write(Path dir, String name, String content) throws IOException {
        Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
    }
}
