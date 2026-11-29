package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * B-32: Pack 의 서명을 검증한다 (D7 10절 "Pack 의 서명", D6 9절 "서명", D2 AD-472, AD-488). 공개 열쇠는 설치 설정에서 받는다.
 *
 * <p>이 설치는 서명이 없는 Pack 도 받는다 (기본값). 열쇠는 시험을 돌릴 때마다 새로 만든다. 서명은 시험이 만든다: 제품은
 * 만들지 않는다. 모든 이름은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PackSignatureApiTests {

	private static final Path PACKS = createPacksDirectory();

	private static final KeyPair KEYS = newKeyPair();

	private static final RequestPostProcessor ADMIN = user("ps-admin").roles(TestRoles.ADMIN_NAMES);

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	MockMvc mvc;

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("tabnit.packs-dir", PACKS::toString);
		registry.add("tabnit.pack-signature.public-keys",
				() -> Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded()));
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 서명이_맞는_Pack은_적재하고_훼손된_Pack은_거부하며_적재된_Pack은_그대로다() throws Exception {
		Path pack = PackCopies.copyInto(PACKS, "ps-signed", text -> text);
		sign(pack, KEYS);
		long start = this.audit.lastId();
		load("ps-signed").andExpect(status().isOk()).andExpect(jsonPath("$.outcome", is("LOADED")));
		// 서명한 Pack 을 검증해 받았다는 것이 감사 기록에 남는다.
		assertThat(this.audit.after(start).stream().filter(row -> "loadPack".equals(row.action())).toList().get(1).detail())
			.isEqualTo("outcome=LOADED; signature=VERIFIED");
		String before = loadedPack("ps-signed");

		// 서명한 뒤에 정의 파일의 버전을 올렸다. 서명은 그대로다.
		Path file = pack.resolve("pack.ttl");
		String text = Files.readString(file, StandardCharsets.UTF_8);
		String edited = text.replaceFirst("tabnit:packVersion \"[^\"]*\"", "tabnit:packVersion \"99\"");
		assertThat(edited).isNotEqualTo(text);
		Files.writeString(file, edited, StandardCharsets.UTF_8);
		long mark = this.audit.lastId();

		load("ps-signed").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")))
			.andExpect(jsonPath("$.problems.length()", is(1)))
			.andExpect(jsonPath("$.problems[0].file", is("pack.ttl")))
			.andExpect(jsonPath("$.problems[0].message", containsString("서명")))
			// 응답에 서버의 폴더 경로를 담지 않는다.
			.andExpect(content().string(not(containsString(PACKS.toString()))));

		assertThat(loadedPack("ps-signed")).isEqualTo(before);
		// 거부의 까닭이 감사 기록에 남는다.
		List<AuditRecord> rows = this.audit.after(mark).stream().filter(row -> "loadPack".equals(row.action())).toList();
		assertThat(rows).hasSize(2);
		assertThat(rows.get(1).outcome()).isEqualTo(AuditOutcome.FAILED);
		assertThat(rows.get(1).httpStatus()).isEqualTo(422);
		assertThat(rows.get(1).target()).isEqualTo("packId=ps-signed");
		assertThat(rows.get(1).detail()).isEqualTo("rejected=SIGNATURE; signature=CONTENT_MISMATCH");

		// 다시 서명하면 받는다.
		sign(pack, KEYS);
		load("ps-signed").andExpect(status().isOk()).andExpect(jsonPath("$.outcome", is("UPDATED")));
	}

	@Test
	void 다른_열쇠로_서명한_Pack은_거부한다() throws Exception {
		Path pack = PackCopies.copyInto(PACKS, "ps-other-key", text -> text);
		sign(pack, newKeyPair());
		long mark = this.audit.lastId();

		load("ps-other-key").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")))
			.andExpect(jsonPath("$.problems[0].file", is("MANIFEST.sig")));

		assertThat(this.audit.after(mark).stream().filter(row -> "loadPack".equals(row.action())).toList().get(1).detail())
			.isEqualTo("rejected=SIGNATURE; signature=SIGNATURE_MISMATCH");
		this.mvc.perform(get("/api/v1/packs").with(ADMIN))
			.andExpect(jsonPath("$.packs[?(@.packId=='ps-other-key')]", hasSize(0)));
	}

	@Test
	void 서명을_요구하지_않는_설치는_서명이_없는_Pack을_받는다() throws Exception {
		PackCopies.copyInto(PACKS, "ps-unsigned", text -> text);
		long mark = this.audit.lastId();

		load("ps-unsigned").andExpect(status().isOk()).andExpect(jsonPath("$.outcome", is("LOADED")));

		// 서명을 검증했다는 항목이 없다: 서명이 없는 Pack 을 받은 적재다.
		assertThat(this.audit.after(mark).stream().filter(row -> "loadPack".equals(row.action())).toList().get(1).detail())
			.doesNotContain("signature");
	}

	private ResultActions load(String packId) throws Exception {
		return this.mvc.perform(post("/api/v1/pack-loads").with(ADMIN).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"packId\":\"" + packId + "\"}"));
	}

	/** 적재된 그 Pack 의 줄 (버전과 적재한 때가 들어 있다). */
	private String loadedPack(String packId) throws Exception {
		String packs = this.mvc.perform(get("/api/v1/packs").with(ADMIN))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		List<Object> found = JsonPath.read(packs, "$.packs[?(@.packId=='" + packId + "')]");
		assertThat(found).hasSize(1);
		return String.valueOf(found.get(0));
	}

	// ── 시험이 서명을 만든다 ────────────────────────────────────────────

	static KeyPair newKeyPair() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
			generator.initialize(new ECGenParameterSpec("secp256r1"));
			return generator.generateKeyPair();
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** 폴더의 모든 파일의 목록을 만들고 서명한다. 앞서 있던 서명 파일은 바꾼다. */
	static void sign(Path pack, KeyPair keys) throws IOException, GeneralSecurityException {
		Files.deleteIfExists(pack.resolve("MANIFEST.sha256"));
		Files.deleteIfExists(pack.resolve("MANIFEST.sig"));
		StringBuilder manifest = new StringBuilder();
		try (Stream<Path> files = Files.walk(pack)) {
			for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
				manifest.append(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))))
					.append("  ")
					.append(pack.relativize(file).toString().replace('\\', '/'))
					.append('\n');
			}
		}
		byte[] bytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
		Files.write(pack.resolve("MANIFEST.sha256"), bytes);
		Signature signature = Signature.getInstance("SHA256withECDSA");
		signature.initSign(keys.getPrivate());
		signature.update(bytes);
		Files.writeString(pack.resolve("MANIFEST.sig"), Base64.getMimeEncoder().encodeToString(signature.sign()) + "\n");
	}

	private static Path createPacksDirectory() {
		try {
			return Files.createTempDirectory("tabnit-pack-signature").toRealPath();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
