package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 증분 수집이 1분에 몇 행을 넣는지 잰다 (카드 A-24, D5 1절의 성능 목표 "증분 수집: 1분에 1만 건 이상", D2 AD-427).
 *
 * <p><b>시험이 아니라 재는 것이다</b>: 보통의 빌드에서는 돌지 않는다. 환경 변수 {@code TABNIT_MEASURE_INCREMENTAL=yes} 를
 * 주고 이 클래스만 돌린다 (docs/D5-data-model.md 1절의 "재는 명령"). 목표에 못 미쳐도 실패로 끝나지 않는다: 잰 값을 적는다.
 * 실패로 끝나는 것은 재지 못했을 때다 (수집이 거부됐다, 넣은 행의 수가 바꾼 행의 수와 다르다).
 *
 * <p>밖의 데이터베이스는 시험의 PostgreSQL 컨테이너의 다른 스키마다 (제품의 저장소와 같은 서버다: 망을 건너는 시간은 들지
 * 않는다). 시험용 Pack 의 의료사업의 표를 지어낸 행으로 크게 만들고, 한 번 통째로 읽어 온 뒤, 행 일부의 값 하나를 바꾸고
 * "지금 돌리기"로 증분 수집을 한 번 돌린다. 잰 시간에는 표를 읽고, 앞에 읽은 표와 견주고, 바뀐 행을 변경 묶음으로 넣고,
 * 그 변동을 조치까지 처리하는 것이 모두 들어 있다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "TABNIT_MEASURE_INCREMENTAL", matches = "yes")
class IncrementalCollectionMeasure {

	private static final RequestPostProcessor OPERATOR = user("inc-operator").roles("SYSTEM_OPERATOR");

	private static final RequestPostProcessor DATA_MANAGER = user("inc-data").roles("DATA_MANAGER");

	private static final String SECRET = "TABNIT_SOURCE_SECRET_";

	/**
	 * 표의 행의 수와, 그 가운데 바꾸는 행의 수. 설치 설정의 기본값 안에서 잰다: 한 번에 읽는 크기의 한도 (기본 20MB)를
	 * 올리지 않는다. 이 표 (다섯 열)는 10만 행이면 그 한도를 넘어 거부되고 (COLLECTION_TOO_LARGE), 한도를 올리면 시험의
	 * 실행기의 메모리 (기본 힙)가 모자랐다: 그래서 그보다 작은 표로 잰다.
	 */
	private static final int[][] SIZES = { { 20_000, 1_000 }, { 20_000, 10_000 }, { 30_000, 30_000 } };

	// (세 번째는 표가 모두 바뀌는 경우다.)

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	PostgreSQLContainer postgres;

	@TempDir
	Path temp;

	MockMvc mvc;

	JdbcTemplate jdbc;

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		// 예약을 보는 일꾼을 띄우지 않는다: 재는 동안 다른 수집이 끼어들지 않게 한다.
		registry.add("tabnit.sources.schedule-tick", () -> "0s");
		// 큰 표를 읽는 데 주는 시간을 넉넉히 둔다 (기본은 60초다).
		registry.add("tabnit.sources.collection-timeout", () -> "10m");
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		this.jdbc = new JdbcTemplate(this.dataSource);
		this.jdbc.execute("create schema if not exists incmeasure");
		System.setProperty(SECRET + "INC_DB", this.postgres.getPassword());
		System.setProperty(SECRET + "INC_DB_TARGET", "postgresql://" + this.postgres.getHost() + ":" + this.postgres.getMappedPort(5432));
	}

	@AfterEach
	void clearSecrets() {
		System.clearProperty(SECRET + "INC_DB");
		System.clearProperty(SECRET + "INC_DB_TARGET");
	}

	@Test
	void 증분_수집이_1분에_몇_행을_넣는지_잰다() throws Exception {
		List<String> report = new ArrayList<>();
		report.add("증분 수집의 측정 (IncrementalCollectionMeasure). 목표: 1분에 1만 건 이상 (D5 1절)");
		for (int i = 0; i < SIZES.length; i++) {
			int rows = SIZES[i][0];
			int changed = SIZES[i][1];
			String packId = "inc-measure-" + i;
			String table = "program_" + i;
			PackCopies.load(this.dataSource, this.temp.resolve(packId), packId, text -> text);
			// 표: 의료사업의 행. 열은 시험용 Pack 의 입력 자료 program 의 것이다. 키는 자리를 맞춰 글자 코드 순과 수의 순이 같다.
			this.jdbc.execute("drop table if exists incmeasure." + table);
			this.jdbc.execute("create table incmeasure." + table
					+ " (\"사업코드\" text, \"사업명\" text, \"운영여부\" text, \"연간목표인원\" text, \"연계사업코드\" text)");
			this.jdbc.update("insert into incmeasure." + table + " select 'P-' || lpad(n::text, 7, '0'), '지어낸 사업 ' || n, '예', '100', ''"
					+ " from generate_series(1, ?) n", rows);
			String sourceId = register(packId, table);

			// 첫 판: 표를 통째로 읽어 온다. 이것이 그 소스에서 마지막으로 읽은 표가 된다.
			long fullStarted = System.nanoTime();
			String full = this.mvc.perform(post("/api/v1/source-collections").contentType(MediaType.APPLICATION_JSON)
				.content("{ \"sourceId\": \"" + sourceId + "\", \"effectiveDate\": \"2026-01-01\" }").with(DATA_MANAGER).with(csrf()))
				// 거부되면 까닭이 보이게 답의 글을 먼저 본다.
				.andExpect(result -> assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"code\""))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			double fullSeconds = (System.nanoTime() - fullStarted) / 1e9;
			assertThat(JsonPath.<String>read(full, "$.outcome")).isEqualTo("ACCEPTED");

			// 행 일부의 값 하나를 바꾼다 (표에 고르게 흩어진 행이다).
			int step = rows / changed;
			assertThat(this.jdbc.update("update incmeasure." + table + " set \"연간목표인원\" = '250'"
					+ " where (substring(\"사업코드\" from 3)::int - 1) % ? = 0", step)).isEqualTo(changed);

			// 증분 수집을 한 번 돌린다 ("지금 돌리기"와 같은 길이다). 도는 동안 이 스레드가 어디에 있는지를 20 ms 마다 본다.
			Sampler sampler = new Sampler(Thread.currentThread());
			Thread watching = new Thread(sampler, "incremental-sampler");
			watching.setDaemon(true);
			watching.start();
			long started = System.nanoTime();
			String run = this.mvc.perform(post("/api/v1/source-collection-runs").contentType(MediaType.APPLICATION_JSON)
				.content("{ \"sourceId\": \"" + sourceId + "\" }").with(DATA_MANAGER).with(csrf()))
				// 거부되면 까닭이 보이게 답의 글을 먼저 본다.
				.andExpect(result -> assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"code\""))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			double seconds = (System.nanoTime() - started) / 1e9;
			sampler.stop();
			watching.join();
			assertThat(run).as("수집의 답").contains("\"incrementCount\":" + changed);

			report.add(String.format("표 %,d행 가운데 %,d행이 바뀜: 증분 수집 %.1f초 = 1분에 %,.0f행 (목표 10,000행 %s). 답: %s", rows,
					changed, seconds, changed / seconds * 60, changed / seconds * 60 >= 10_000 ? "이상" : "미만",
					run.length() > 300 ? run.substring(0, 300) + "…" : run));
			report.addAll(sampler.summary());
			report.add(String.format("  참고: 그 표를 처음 통째로 읽어 온 것 (%,d행) %.1f초 = 1분에 %,.0f행", rows, fullSeconds,
					rows / fullSeconds * 60));
		}
		Path out = Path.of("build", "incremental-collection-measure.txt");
		Files.createDirectories(out.getParent());
		Files.write(out, report, StandardCharsets.UTF_8);
		report.forEach(System.out::println);
	}

	/**
	 * 재는 스레드가 어디에 있는지를 20 ms 마다 보고 센다 (제품의 코드를 고치지 않고 시간이 어디에 드는지 본다).
	 * 본 횟수의 몫이 시간의 몫의 어림이다. 제품의 코드 (com.altumlab.tabnit)의 프레임만 센다.
	 */
	private static final class Sampler implements Runnable {

		private static final String PRODUCT = "com.altumlab.tabnit.";

		private final Thread watched;

		private volatile boolean running = true;

		private int samples;

		private int inDatabase;

		/** 단계: 요청을 받은 곳에서 안으로 들어간 제품의 프레임 넷 (바깥에서 안으로). */
		private final java.util.Map<String, Integer> phases = new java.util.TreeMap<>();

		/** 가장 안쪽의 제품의 프레임. */
		private final java.util.Map<String, Integer> innermost = new java.util.TreeMap<>();

		Sampler(Thread watched) {
			this.watched = watched;
		}

		void stop() {
			this.running = false;
		}

		@Override
		public void run() {
			while (this.running) {
				StackTraceElement[] stack = this.watched.getStackTrace();
				List<String> product = new ArrayList<>();
				boolean database = false;
				// 스택은 안쪽이 먼저다: 바깥에서 안으로 놓는다. 이 측정의 클래스와 시험의 도구는 뺀다.
				for (int i = stack.length - 1; i >= 0; i--) {
					String type = stack[i].getClassName();
					if (type.startsWith("org.postgresql.")) {
						database = true;
					}
					if (type.startsWith(PRODUCT) && !type.contains("IncrementalCollectionMeasure") && !type.contains("$$")) {
						String name = type.substring(PRODUCT.length()) + "." + stack[i].getMethodName();
						if (product.isEmpty() || !product.get(product.size() - 1).equals(name)) {
							product.add(name);
						}
					}
				}
				if (!product.isEmpty()) {
					this.samples++;
					if (database) {
						this.inDatabase++;
					}
					// 걸러 내는 층 (보안, 감사)을 지나 컨트롤러부터 센다.
					int from = 0;
					for (int i = 0; i < product.size(); i++) {
						if (product.get(i).contains("Controller.")) {
							from = i;
							break;
						}
					}
					List<String> inside = product.subList(from, product.size());
					this.phases.merge(String.join(" > ", inside.subList(0, Math.min(4, inside.size()))), 1, Integer::sum);
					this.innermost.merge(product.get(product.size() - 1), 1, Integer::sum);
				}
				try {
					Thread.sleep(20);
				}
				catch (InterruptedException e) {
					return;
				}
			}
		}

		List<String> summary() {
			List<String> lines = new ArrayList<>();
			lines.add(String.format("  어디에 있었나 (20 ms 마다 %,d번 봤다. 그 가운데 데이터베이스의 답을 기다리던 것 %d%%)", this.samples,
					this.samples == 0 ? 0 : Math.round(100.0 * this.inDatabase / this.samples)));
			lines.add("  단계 (바깥에서 안으로 넷까지):");
			top(this.phases, 10, lines);
			lines.add("  가장 안쪽의 제품의 코드:");
			top(this.innermost, 10, lines);
			return lines;
		}

		private void top(java.util.Map<String, Integer> counts, int howMany, List<String> lines) {
			counts.entrySet().stream()
				.sorted((left, right) -> right.getValue() != left.getValue().intValue() ? Integer.compare(right.getValue(), left.getValue())
						: left.getKey().compareTo(right.getKey()))
				.limit(howMany)
				.forEach(entry -> lines.add(String.format("    %3d%%  %s", Math.round(100.0 * entry.getValue() / this.samples), entry.getKey())));
		}

	}

	private String register(String packId, String table) throws Exception {
		String json = "{ \"packId\": \"" + packId + "\", \"name\": \"program-table\", \"kind\": \"DATABASE\", \"databaseKind\": \"POSTGRESQL\","
				+ " \"host\": \"" + this.postgres.getHost() + "\", \"port\": " + this.postgres.getMappedPort(5432) + ", \"database\": \""
				+ this.postgres.getDatabaseName() + "\", \"table\": \"incmeasure." + table + "\", \"username\": \""
				+ this.postgres.getUsername() + "\", \"secretName\": \"INC_DB\", \"inputSourceId\": \"program\","
				+ " \"orderColumns\": [\"사업코드\"] }";
		String body = this.mvc
			.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON).content(json).with(OPERATOR).with(csrf()))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		return JsonPath.read(body, "$.id");
	}

}
