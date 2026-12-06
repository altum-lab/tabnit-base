package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * E-36 (D2 AD-564, D7 9절 "화면의 백업과 복원"): 백업의 API 가 받고, 확인하고, 돌려주는 것. 규격은 docs/api/openapi.yaml 의
 * listBackups, createBackup, downloadBackupFile, uploadBackupSummary, uploadBackupFile, restoreBackup 다.
 *
 * <p>여기서는 파일을 뜨는 도구를 지어낸 것으로 바꾼다 (시험을 돌리는 PC 에 pg_dump 가 없을 수 있고, 복원은 다른 시험과 나눠
 * 쓰는 저장소를 바꿔 끼운다). 실제 도구로 뜨고 복원하는 것은 {@link BackupServiceTest} 가 제 저장소에서 본다. 권한의 줄은
 * RolesApiTests 가 본다. 값은 지어낸 것이다.
 */
@Import({ TestcontainersConfiguration.class, BackupsApiTests.FakeTools.class })
@SpringBootTest
class BackupsApiTests {

	private static final RequestPostProcessor OPERATOR = user("bka-operator").roles("SYSTEM_OPERATOR");

	private static final Path DIR;

	static {
		try {
			DIR = Files.createTempDirectory("tabnit-backups-api");
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("tabnit.backups.dir", DIR::toString);
		registry.add("tabnit.version", () -> "9.9.9-test");
		registry.add("tabnit.backups.max-upload-bytes", () -> "1000");
	}

	/** 지어낸 도구: 뜨면 정해진 머리로 시작하는 파일을 쓰고, 그 머리가 있는 파일만 백업 파일로 읽는다. */
	@TestConfiguration(proxyBeanMethods = false)
	static class FakeTools {

		@Bean
		PgTools pgTools() {
			return new PgTools() {

				@Override
				public void dump(String database, String snapshotId, Path target) throws Failure {
					try {
						Files.writeString(target, "PGDMP 지어낸 백업 " + snapshotId);
					}
					catch (IOException e) {
						throw new Failure("쓰지 못했습니다", e);
					}
				}

				@Override
				public void check(Path file) throws Failure {
					try {
						if (!Files.readString(file).startsWith("PGDMP")) {
							throw new Failure("백업 파일이 아닙니다");
						}
					}
					catch (IOException e) {
						throw new Failure("읽지 못했습니다", e);
					}
				}

				@Override
				public void restore(String database, Path file, String username, String password) throws Failure {
					throw new Failure("이 시험은 복원하지 않습니다");
				}
			};
		}
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	MockMvc mvc;

	@BeforeEach
	void setUp() throws IOException {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		try (var files = Files.list(DIR)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				Files.delete(file);
			}
		}
	}

	@Test
	void 백업을_뜨면_목록에_보이고_두_파일을_내려받을_수_있으며_감사_기록에_남는다() throws Exception {
		this.mvc.perform(get("/api/v1/backups").with(OPERATOR)).andExpect(status().isOk())
			.andExpect(jsonPath("$.enabled").value(true))
			.andExpect(jsonPath("$.restoresRestart").value(false))
			.andExpect(jsonPath("$.maxUploadBytes").value(1000))
			.andExpect(jsonPath("$.backups", hasSize(0)));
		long mark = this.audit.lastId();

		String made = this.mvc.perform(post("/api/v1/backups").with(OPERATOR).with(csrf())).andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value("9.9.9-test"))
			.andExpect(jsonPath("$.restorable").value(true))
			.andExpect(jsonPath("$.problem").doesNotExist())
			.andExpect(jsonPath("$.tables").isNumber())
			.andExpect(jsonPath("$.rows").isNumber())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String name = JsonPath.read(made, "$.name");
		String sha256 = JsonPath.read(made, "$.sha256");
		assertThat(name).matches("tabnit-[0-9]{8}-[0-9]{6}\\.dump");

		this.mvc.perform(get("/api/v1/backups").with(OPERATOR)).andExpect(status().isOk())
			.andExpect(jsonPath("$.backups", hasSize(1)))
			.andExpect(jsonPath("$.backups[0].name").value(name))
			.andExpect(jsonPath("$.backups[0].sha256").value(sha256));
		// 누가 무엇을 떴는지: 시작과 성공의 줄.
		assertThat(this.audit.after(mark).stream().filter(row -> "backup".equals(row.action()))
			.map(row -> row.actor() + " " + row.target() + " " + row.outcome()).toList())
			.containsExactly("bka-operator file=" + name + " STARTED", "bka-operator file=" + name + " SUCCESS");

		// 내려받기: 백업 파일과 그 곁의 파일. 남겨 두지 말라고 알린다.
		byte[] dump = this.mvc.perform(get("/api/v1/backup-files").param("name", name).param("part", "DUMP").with(OPERATOR))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Disposition", "attachment; filename=\"" + name + "\""))
			.andExpect(header().string("Cache-Control", "no-store"))
			.andReturn().getResponse().getContentAsByteArray();
		assertThat(new String(dump, StandardCharsets.UTF_8)).startsWith("PGDMP");
		this.mvc.perform(get("/api/v1/backup-files").param("name", name).param("part", "SUMMARY").with(OPERATOR))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Disposition", "attachment; filename=\"" + name + ".summary\""))
			.andExpect(content().string(org.hamcrest.Matchers.containsString("sha256=" + sha256)));
		// 내려받은 것이 감사 기록에 남는다 (요청마다 시작과 결과의 줄).
		assertThat(this.audit.after(mark).stream()
			.filter(row -> "downloadBackupFile".equals(row.action()) && row.outcome() == com.altumlab.tabnit.common.AuditOutcome.SUCCESS)
			.map(row -> row.target()).toList()).containsExactly("name=" + name + "; part=DUMP", "name=" + name + "; part=SUMMARY");
		// 틀린 요청.
		this.mvc.perform(get("/api/v1/backup-files").param("name", name).param("part", "ALL").with(OPERATOR))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BACKUP_PART"));
		this.mvc.perform(get("/api/v1/backup-files").param("name", "../../etc/passwd").param("part", "DUMP").with(OPERATOR))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BACKUP_NAME"));
		this.mvc.perform(get("/api/v1/backup-files").param("name", "nope.dump").param("part", "DUMP").with(OPERATOR))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BACKUP_NOT_FOUND"));
	}

	@Test
	void 백업을_두_걸음으로_올리면_지문이_맞을_때만_목록에_들어간다() throws Exception {
		byte[] dump = "PGDMP 다른 서버에서 뜬 것".getBytes(StandardCharsets.UTF_8);
		Path temp = Files.write(Files.createTempFile("bka", ".bin"), dump);
		String summary = new BackupFiles.Summary("1.2.3", BackupFiles.sha256(temp), new java.util.TreeMap<>(java.util.Map.of("a", 4L, "b", 6L)))
			.format();
		String summaryJson = "{ \"name\": \"moved.dump\", \"summary\": " + "\"" + summary.replace("\n", "\\n") + "\""
				+ " }";

		// 곁의 파일을 먼저 보내지 않으면 받지 않는다.
		upload("moved.dump", dump).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BACKUP_SUMMARY_MISSING"));
		this.mvc.perform(post("/api/v1/backup-summary-uploads").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"name\": \"moved.dump\", \"summary\": \"꼴이 아니다\" }").with(OPERATOR).with(csrf()))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BACKUP_SUMMARY"));
		this.mvc.perform(post("/api/v1/backup-summary-uploads").contentType(MediaType.APPLICATION_JSON)
			.content(summaryJson.replace("moved.dump", "a b.dump")).with(OPERATOR).with(csrf()))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BACKUP_NAME"));

		// 지문이 다른 파일: 받지 않는다. 곁의 파일도 다시 보내야 한다.
		sendSummary(summaryJson);
		upload("moved.dump", "PGDMP 다른 내용".getBytes(StandardCharsets.UTF_8)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BACKUP_FILE_MISMATCH"));
		upload("moved.dump", dump).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BACKUP_SUMMARY_MISSING"));
		// 한도를 넘는 파일.
		sendSummary(summaryJson);
		upload("moved.dump", new byte[1001]).andExpect(status().is(413)).andExpect(jsonPath("$.code").value("BACKUP_TOO_LARGE"));

		// 맞는 한 벌.
		long mark = this.audit.lastId();
		sendSummary(summaryJson);
		upload("moved.dump", dump).andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("moved.dump"))
			.andExpect(jsonPath("$.version").value("1.2.3"))
			.andExpect(jsonPath("$.tables").value(2))
			.andExpect(jsonPath("$.rows").value(10));
		this.mvc.perform(get("/api/v1/backups").with(OPERATOR)).andExpect(status().isOk())
			.andExpect(jsonPath("$.backups", hasSize(1)));
		assertThat(this.audit.after(mark).stream().filter(row -> "uploadBackup".equals(row.action()))
			.map(row -> row.actor() + " " + row.target()).toList()).containsExactly("bka-operator file=moved.dump");
		// 같은 이름으로 다시 올릴 수 없다.
		this.mvc.perform(post("/api/v1/backup-summary-uploads").contentType(MediaType.APPLICATION_JSON).content(summaryJson)
			.with(OPERATOR).with(csrf())).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BACKUP_EXISTS"));
	}

	@Test
	void 복원은_파일의_이름을_그대로_입력해야_하고_넣지_못하면_쓰던_자료는_그대로라고_알린다() throws Exception {
		String made = this.mvc.perform(post("/api/v1/backups").with(OPERATOR).with(csrf())).andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String name = JsonPath.read(made, "$.name");

		restore("{ \"name\": \"" + name + "\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RESTORE_NOT_CONFIRMED"))
			.andExpect(jsonPath("$.field").value("confirmName"));
		restore("{ \"name\": \"" + name + "\", \"confirmName\": \"tabnit.dump\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RESTORE_NOT_CONFIRMED"));
		restore("{ \"name\": \"nope.dump\", \"confirmName\": \"nope.dump\" }").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BACKUP_NOT_FOUND"));
		restore("{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BACKUP_NAME"));
		// 지어낸 도구는 넣지 못한다: 복원하지 않고, 쓰던 자료는 그대로라고 알리고, 실패가 감사 기록에 남는다.
		long mark = this.audit.lastId();
		restore("{ \"name\": \"" + name + "\", \"confirmName\": \"" + name + "\" }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RESTORE_FAILED"))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("지금의 데이터는 그대로")));
		assertThat(this.audit.after(mark).stream().filter(row -> "restore".equals(row.action()))
			.map(row -> row.actor() + " " + row.outcome() + " " + row.detail()).toList())
			.containsExactly("bka-operator STARTED null", "bka-operator FAILED reason=restoreFailed");
		// 복원이 끝났으므로 다른 요청을 다시 받는다.
		this.mvc.perform(get("/api/v1/backups").with(OPERATOR)).andExpect(status().isOk());
	}

	private void sendSummary(String json) throws Exception {
		this.mvc.perform(post("/api/v1/backup-summary-uploads").contentType(MediaType.APPLICATION_JSON).content(json).with(OPERATOR)
			.with(csrf())).andExpect(status().isNoContent());
	}

	private org.springframework.test.web.servlet.ResultActions upload(String name, byte[] body) throws Exception {
		return this.mvc.perform(post("/api/v1/backup-uploads").param("name", name).contentType(MediaType.APPLICATION_OCTET_STREAM)
			.content(body).with(OPERATOR).with(csrf()));
	}

	private org.springframework.test.web.servlet.ResultActions restore(String json) throws Exception {
		return this.mvc.perform(post("/api/v1/backup-restores").contentType(MediaType.APPLICATION_JSON).content(json).with(OPERATOR)
			.with(csrf()));
	}

}
