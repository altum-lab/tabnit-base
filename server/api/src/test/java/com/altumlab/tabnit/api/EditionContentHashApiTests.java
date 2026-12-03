package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * C-30 수용 기준: 판의 답에 원본의 해시 (SHA-256, 16진수)가 있다. 올린 파일의 바이트에서 난 값이고, 같은 내용이면 같다
 * (D7 5절, D2 AD-504).
 *
 * <p>시험용 Pack 의 사본에 그 Pack 의 자료를 올린다. 기대하는 해시는 이 시험이 올린 바이트에서 따로 계산한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EditionContentHashApiTests {

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).build();
	}

	@Test
	void 올린_판의_답과_지난_판의_목록과_판_하나의_답에_올린_바이트의_해시가_있다() throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("hash"), "hash-up", text -> text);
		byte[] first = Files.readAllBytes(pack.resolve("data/guideline-v1.csv"));
		byte[] second = Files.readAllBytes(pack.resolve("data/guideline-v2.csv"));

		String firstId = JsonPath.read(upload("hash-up", "2026-01-01", "guideline-v1.csv", first)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.contentHash").value(sha256(first)))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8), "$.editionId");
		upload("hash-up", "2026-02-01", "guideline-v2.csv", second)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.contentHash").value(sha256(second)));
		assertThat(sha256(first)).isNotEqualTo(sha256(second)).matches("[0-9a-f]{64}");

		// 지난 판의 목록 (새것부터)과 판 하나의 답도 같은 값을 준다.
		this.mvc.perform(get("/api/v1/editions").param("packId", "hash-up"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.editions[0].contentHash").value(sha256(second)))
			.andExpect(jsonPath("$.editions[1].contentHash").value(sha256(first)));
		this.mvc.perform(get("/api/v1/edition").param("editionId", firstId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.contentHash").value(sha256(first)));
	}

	@Test
	void 같은_파일을_다시_올려_판이_생기지_않으면_답의_해시는_그_앞_판의_것이다() throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("same"), "hash-same", text -> text);
		byte[] file = Files.readAllBytes(pack.resolve("data/guideline-v1.csv"));
		upload("hash-same", "2026-01-01", "guideline-v1.csv", file).andExpect(status().isOk());

		upload("hash-same", "2026-02-01", "다른-이름.csv", file)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.contentHash").value(sha256(file)));
	}

	@Test
	void 바꾸는_것이_없는_변경_묶음의_답의_해시는_올린_파일의_것이_아니라_앞_판의_것이다() throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("partial"), "hash-partial", text -> text);
		byte[] full = Files.readAllBytes(pack.resolve("data/guideline-v1.csv"));
		upload("hash-partial", "2026-01-01", "guideline-v1.csv", full).andExpect(status().isOk());

		// 앞 판의 한 행만 그대로 담은 변경 묶음: 올린 바이트는 다르지만 바꾸는 것이 없다.
		String[] lines = new String(full, StandardCharsets.UTF_8).split("\\R");
		byte[] bundle = (lines[0] + "\n" + lines[1] + "\n").getBytes(StandardCharsets.UTF_8);
		assertThat(sha256(bundle)).isNotEqualTo(sha256(full));

		this.mvc.perform(multipart("/api/v1/editions").file(new MockMultipartFile("file", "bundle.csv", "text/csv", bundle))
				.param("packId", "hash-partial")
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-02-01")
				.param("kind", "PARTIAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.contentHash").value(sha256(full)));
	}

	@Test
	void 변경_묶음으로_생긴_판의_해시는_올린_묶음의_바이트의_것이다() throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("bundle"), "hash-bundle", text -> text);
		upload("hash-bundle", "2026-01-01", "guideline-v1.csv", Files.readAllBytes(pack.resolve("data/guideline-v1.csv")))
			.andExpect(status().isOk());
		// 둘째 판의 파일을 묶음으로 올린다: 바뀐 행이 있어 판이 된다.
		byte[] bundle = Files.readAllBytes(pack.resolve("data/guideline-v2.csv"));

		this.mvc.perform(multipart("/api/v1/editions").file(new MockMultipartFile("file", "bundle.csv", "text/csv", bundle))
				.param("packId", "hash-bundle")
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-02-01")
				.param("kind", "PARTIAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.kind").value("PARTIAL"))
			.andExpect(jsonPath("$.contentHash").value(sha256(bundle)));
	}

	private ResultActions upload(String packId, String effectiveDate, String fileName, byte[] content) throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions").file(new MockMultipartFile("file", fileName, "text/csv", content))
			.param("packId", packId)
			.param("inputSourceId", "guideline")
			.param("effectiveDate", effectiveDate));
	}

	private static String sha256(byte[] content) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
	}

}
