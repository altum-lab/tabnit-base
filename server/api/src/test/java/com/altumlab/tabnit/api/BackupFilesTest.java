package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * E-36 (D2 AD-564): 백업 파일의 폴더를 다루는 것. 파일의 이름의 규칙, 곁의 .summary 를 읽고 쓰는 것, 목록. 데이터베이스와
 * 무관한 일반 시험이다. 값은 지어낸 것이다.
 */
class BackupFilesTest {

	private static final String SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

	@TempDir
	Path dir;

	@Test
	void summary_는_설치_스크립트가_쓰는_꼴_그대로_쓰고_읽는다() {
		TreeMap<String, Long> counts = new TreeMap<>();
		counts.put("entity", 12L);
		counts.put("app_user", 3L);
		counts.put("relation", 0L);
		BackupFiles.Summary summary = new BackupFiles.Summary("0.1.0-SNAPSHOT", SHA, counts);

		String text = summary.format();

		// 버전, 지문, 표의 수, 행의 수, 그리고 표마다의 줄 (이름의 순).
		assertThat(text).isEqualTo("version=0.1.0-SNAPSHOT\nsha256=" + SHA + "\ntables=3\nrows=15\nrows.app_user=3\nrows.entity=12\nrows.relation=0\n");
		assertThat(BackupFiles.Summary.parse(text)).isEqualTo(summary);
		assertThat(summary.tables()).isEqualTo(3);
		assertThat(summary.rows()).isEqualTo(15);
	}

	@Test
	void 꼴이_틀린_summary_는_읽지_않는다() {
		String good = "version=1\nsha256=" + SHA + "\ntables=1\nrows=2\nrows.a=2\n";
		assertThat(BackupFiles.Summary.parse(good).counts()).containsEntry("a", 2L);
		for (String bad : List.of("", "version=1\n", good.replace("rows.a=2", "rows.a=둘"), good.replace("rows.a=2", "rows.a b=2"),
				good.replace(SHA, "짧다"), good.replace("tables=1", "tables=2"), good.replace("rows=2", "rows=3"),
				good + "rows.a=2\n", good + "extra=1\n", good.replace("sha256=" + SHA + "\n", ""),
				// 앞 판의 형식 (표마다의 행의 수가 없다).
				"version=1\nsha256=" + SHA + "\nentities=3\nrelations=4\n")) {
			assertThatThrownBy(() -> BackupFiles.Summary.parse(bad)).as(bad).isInstanceOf(BackupFiles.InvalidSummaryException.class);
		}
	}

	@Test
	void 파일의_이름은_폴더를_벗어나지_못하는_꼴만_받는다() {
		for (String ok : List.of("tabnit-20261206-010203.dump", "a.dump", "from-other.server_1.dump")) {
			assertThat(BackupFiles.acceptableName(ok)).as(ok).isTrue();
		}
		for (String bad : List.of("", ".dump", "a", "a.dump.summary", "../a.dump", "a/b.dump", "a\\b.dump", "a$b.dump", "a b.dump", "한글.dump",
				".hidden.dump", "a.dump.part", "a".repeat(120) + ".dump", "a\u0000.dump")) {
			assertThat(BackupFiles.acceptableName(bad)).as(bad).isFalse();
		}
	}

	@Test
	void 목록은_한_벌이_다_있는_것을_이름의_거꾸로_순으로_주고_하다_만_파일은_보이지_않는다() throws Exception {
		BackupFiles files = new BackupFiles(Optional.of(this.dir));
		write("tabnit-20261201-000000.dump", "첫째", "version=1\nsha256=" + SHA + "\ntables=1\nrows=2\nrows.a=2\n");
		write("tabnit-20261203-000000.dump", "셋째", "version=2\nsha256=" + SHA + "\ntables=1\nrows=5\nrows.a=5\n");
		// 곁의 파일이 없는 것, 곁의 파일이 상한 것, 하다 만 것, 무관한 파일.
		Files.writeString(this.dir.resolve("alone.dump"), "혼자");
		write("broken.dump", "상함", "이것은 summary 가 아니다\n");
		Files.writeString(this.dir.resolve("partial.dump.part"), "하다 만 것");
		Files.writeString(this.dir.resolve("notes.txt"), "무관");

		List<BackupFiles.Entry> listed = files.list();

		assertThat(listed).extracting(BackupFiles.Entry::name)
			.containsExactly("tabnit-20261203-000000.dump", "tabnit-20261201-000000.dump", "broken.dump", "alone.dump");
		assertThat(listed.get(0).summary().rows()).isEqualTo(5);
		assertThat(listed.get(0).sizeBytes()).isEqualTo("셋째".getBytes(StandardCharsets.UTF_8).length);
		assertThat(listed.get(0).problem()).isNull();
		// 복원할 수 없는 것은 까닭과 함께 보인다.
		assertThat(listed.get(2).summary()).isNull();
		assertThat(listed.get(2).problem()).isEqualTo("SUMMARY_INVALID");
		assertThat(listed.get(3).problem()).isEqualTo("SUMMARY_MISSING");
		// 두 번 읽어도 같다.
		assertThat(files.list()).isEqualTo(listed);
		assertThat(files.find("tabnit-20261203-000000.dump")).contains(listed.get(0));
		assertThat(files.find("../notes.txt")).isEmpty();
		assertThat(files.find("nope.dump")).isEmpty();
	}

	@Test
	void 폴더를_정하지_않았으면_쓸_수_없다고_알리고_없는_폴더는_빈_목록이다() {
		BackupFiles none = new BackupFiles(Optional.empty());
		assertThat(none.configured()).isFalse();
		assertThat(none.list()).isEmpty();
		BackupFiles missing = new BackupFiles(Optional.of(this.dir.resolve("없는-폴더")));
		assertThat(missing.configured()).isTrue();
		assertThat(missing.list()).isEmpty();
	}

	@Test
	void 지문은_파일의_내용의_SHA_256_이다() throws Exception {
		Path file = this.dir.resolve("x.dump");
		Files.writeString(file, "abc");
		assertThat(BackupFiles.sha256(file)).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	private void write(String name, String dump, String summary) throws Exception {
		Files.writeString(this.dir.resolve(name), dump);
		Files.writeString(this.dir.resolve(name + ".summary"), summary);
	}
}
