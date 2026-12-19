package com.altumlab.tabnit.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 실제 모델로 돌려 보는 실행기 (카드 N-14)가 물음의 파일을 읽는 부분. 제품과 모델을 띄우지 않는다. 틀린 꼴의 파일을 말없이
 * 받지 않는지를 본다. 모든 이름과 값은 지어낸 것이다.
 */
class AssistTrialTest {

    private static Path write(Path folder, String text) throws Exception {
        Path file = folder.resolve(AssistTrialMain.FILE);
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void 물음의_파일을_읽는다(@TempDir Path folder) throws Exception {
        AssistTrialMain.Trial trial = AssistTrialMain.read(write(folder, """
                scenario: S-09
                users:
                  - { loginId: 가, roles: [FIELD_OFFICER] }
                  - { loginId: 나, roles: [RULE_MANAGER, DATA_MANAGER] }
                asks:
                  - { as: 가, screen: 화면-하나, packId: "{pack}", focusId: { action: first }, question: 물음 하나, questionId: 하나.둘 }
                  - { as: 나, screen: 화면-둘, focusId: "{pack}|유형|K-1", asOf: "2026-01-01", question: 물음 둘 }
                """));
        assertThat(trial.scenario()).isEqualTo("S-09");
        assertThat(trial.users()).containsExactly(Map.entry("가", List.of("FIELD_OFFICER")), Map.entry("나", List.of("RULE_MANAGER", "DATA_MANAGER")));
        assertThat(trial.asks()).extracting(AssistTrialMain.Ask::as).containsExactly("가", "나");
        // 묻는 사람 (as)은 본문에서 뺀다. 나머지는 적힌 그대로다 ({pack} 은 돌릴 때 바꾼다).
        assertThat(trial.asks().get(0).body()).containsOnlyKeys("screen", "packId", "focusId", "question", "questionId");
        assertThat(trial.asks().get(0).body().get("focusId")).isEqualTo(Map.of("action", "first"));
        assertThat(trial.asks().get(1).body().get("focusId")).isEqualTo("{pack}|유형|K-1");
    }

    @Test
    void 저장소의_Pack_의_물음의_파일이_읽힌다() throws Exception {
        // 실행기는 Pack 을 가리지 않는다: 물음의 파일이 있는 Pack 마다 꼴이 맞는지를 본다.
        for (Path pack : VerifyMain.packFolders(Path.of("../packs"))) {
            Path file = pack.resolve("questions").resolve(AssistAcceptanceMain.FOLDER).resolve(AssistTrialMain.FILE);
            if (Files.isRegularFile(file)) {
                assertThat(AssistTrialMain.read(file).asks()).as(pack.getFileName().toString()).isNotEmpty();
            }
        }
    }

    @Test
    void 틀린_꼴의_파일은_무엇이_틀렸는지와_함께_받지_않는다(@TempDir Path folder) throws Exception {
        String users = "users:\n  - { loginId: 가, roles: [FIELD_OFFICER] }\n";
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder, users + "asks:\n  - { as: 가, screen: s, question: q }\n")))
            .hasMessageContaining("scenario");
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder, "scenario: S-01\n" + users + "asks: []\n"))).hasMessageContaining("asks");
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder, "scenario: S-01\n" + users + "asks:\n  - { as: 나, screen: s, question: q }\n")))
            .hasMessageContaining("1째 물음").hasMessageContaining("as");
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder, "scenario: S-01\n" + users + "asks:\n  - { as: 가, question: q }\n")))
            .hasMessageContaining("screen");
        // 이름을 잘못 적은 항목, 모르는 꼴의 열어 둘 것, 없는 역할.
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder,
                "scenario: S-01\n" + users + "asks:\n  - { as: 가, screen: s, question: q, questionID: x }\n"))).hasMessageContaining("questionID");
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder,
                "scenario: S-01\n" + users + "asks:\n  - { as: 가, screen: s, question: q, focusId: { entity: first } }\n")))
            .hasMessageContaining("focusId");
        assertThatThrownBy(() -> AssistTrialMain.read(write(folder,
                "scenario: S-01\nusers:\n  - { loginId: 가, roles: [NO_SUCH_ROLE] }\nasks:\n  - { as: 가, screen: s, question: q }\n")))
            .hasMessageContaining("NO_SUCH_ROLE");
        assertThatThrownBy(() -> AssistTrialMain.read(folder.resolve("없는-파일.yaml"))).hasMessageContaining("읽지 못했습니다");
    }
}
