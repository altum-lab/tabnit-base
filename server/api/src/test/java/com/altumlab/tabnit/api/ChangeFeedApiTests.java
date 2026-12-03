package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.EditionKind;
import com.altumlab.tabnit.link.EditionRecords;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.HexFormat;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * C-21 수용 기준: 서명이 맞는 변동 피드는 담긴 변동의 수만큼 변동 이벤트를 만들고, 서명이 훼손된 피드는 거부한다. 피드는
 * 변경 묶음이다. 거부의 코드가 감사 기록에 남는다 (D7 5절 "변동 피드", D2 AD-497). 규격은 docs/api/openapi.yaml 의
 * submitChangeFeed 다.
 *
 * <p>시험용 Pack 의 사본에 넣는다. 피드를 보내는 쪽의 열쇠는 이 시험이 만들고, 그 공개 열쇠를 설치 설정으로 준다. 시험마다
 * Pack 의 식별자를 바꾼다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ChangeFeedApiTests {

	private static final KeyPair SENDER = keys();

	private static final KeyPair STRANGER = keys();

	/** 운영지침의 둘째 판을 묶음으로 적은 것: G-01 을 고치고, G-03 을 지우고, G-04 를 더한다. G-02 는 담지 않는다. */
	private static final String FEED = """
			지침번호,제목,점검주기일,tabnit_change
			G-01,방문 건강 관리 운영 기준,14,
			G-03,,,REMOVE
			G-04,이동 검진 운영 기준,60,UPSERT
			""";

	@DynamicPropertySource
	static void feedKeys(DynamicPropertyRegistry registry) {
		registry.add("tabnit.feed-signature.public-keys",
				() -> Base64.getEncoder().encodeToString(SENDER.getPublic().getEncoded()));
		// Pack 의 서명의 열쇠는 따로다: 그 열쇠로 서명한 피드는 받지 않는다 (D2 AD-497).
		registry.add("tabnit.pack-signature.public-keys",
				() -> Base64.getEncoder().encodeToString(STRANGER.getPublic().getEncoded()));
	}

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
	void 서명이_맞는_피드는_변경_묶음으로_들어가_담긴_변동의_수만큼_변동_이벤트가_생기고_처리된다() throws Exception {
		String packId = "feed-ok";
		first(packId);
		byte[] content = FEED.getBytes(StandardCharsets.UTF_8);
		String manifest = manifest(content, packId + "/guideline/2026-03-01");

		feed(packId, "guideline", "2026-03-01", content, manifest, sign(SENDER, manifest)).andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.editionId").value(packId + "|guideline|2"))
			.andExpect(jsonPath("$.kind").value("PARTIAL"))
			.andExpect(jsonPath("$.changes", hasSize(3)))
			.andExpect(jsonPath("$.changes[0].itemKey").value("G-01"))
			.andExpect(jsonPath("$.changes[0].kind").value("CHANGED"))
			.andExpect(jsonPath("$.changes[1].kind").value("REMOVED"))
			.andExpect(jsonPath("$.changes[2].kind").value("ADDED"));

		EditionRecords editions = new EditionRecords(this.dataSource);
		assertThat(editions.findEdition(packId + "|guideline|2").orElseThrow().kind()).isEqualTo(EditionKind.PARTIAL);
		assertThat(editions.changeEvents(packId + "|guideline|2")).hasSize(3)
			.allSatisfy(event -> assertThat(event.status()).isEqualTo(ChangeEventStatus.PROCESSED));
		// 목록과 서명을 파일 부분으로 보내도 받는다: 끝에 줄바꿈이 있는 목록, 줄을 나눈 base64 의 서명 (보내는 쪽이 만든 파일
		// 그대로다). 같은 피드라 판은 생기지 않는다 (변경 묶음의 규칙).
		String wrapped = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
			.encodeToString(Base64.getDecoder().decode(sign(SENDER, manifest))) + "\n";
		this.mvc
			.perform(multipart("/api/v1/change-feeds").file(new MockMultipartFile("file", "피드.csv", "text/csv", content))
				.file(new MockMultipartFile("manifest", "feed.manifest", "text/plain", manifest.getBytes(StandardCharsets.UTF_8)))
				.file(new MockMultipartFile("signature", "feed.sig", "text/plain", wrapped.getBytes(StandardCharsets.US_ASCII)))
				.param("packId", packId)
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-03-01"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"));
		// 같은 피드를 다시 넣으면 판이 생기지 않는다 (변경 묶음의 규칙).
		feed(packId, "guideline", "2026-03-01", content, manifest, sign(SENDER, manifest)).andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"));
		// 감사 기록: 서명을 검증했고 어느 판이 됐는가.
		assertThat(audit(packId)).contains("signature=VERIFIED; outcome=ACCEPTED; editionId=" + packId + "|guideline|2");
	}

	@Test
	void 서명이_훼손됐거나_다른_곳에_넣도록_서명한_피드는_거부하고_변동_이벤트가_생기지_않으며_코드가_감사_기록에_남는다() throws Exception {
		String packId = "feed-bad";
		first(packId);
		byte[] content = FEED.getBytes(StandardCharsets.UTF_8);
		String manifest = manifest(content, packId + "/guideline/2026-03-01");
		String signature = sign(SENDER, manifest);

		// 내용을 한 글자 고친 것 (서명은 그대로).
		byte[] tampered = FEED.replace("14", "15").getBytes(StandardCharsets.UTF_8);
		feed(packId, "guideline", "2026-03-01", tampered, manifest, signature).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("FEED_CONTENT_MISMATCH"))
			.andExpect(jsonPath("$.detail").isNotEmpty());
		// 믿지 않는 열쇠의 서명 (이 설치에서 Pack 의 서명의 열쇠다: 피드에는 쓰지 못한다), 고친 서명.
		feed(packId, "guideline", "2026-03-01", content, manifest, sign(STRANGER, manifest)).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_SIGNATURE_MISMATCH"));
		feed(packId, "guideline", "2026-03-01", content, manifest, "서명이 아니다").andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_SIGNATURE_MISMATCH"));
		// 다른 적용일, 다른 입력 자료로 다시 넣기.
		feed(packId, "guideline", "2026-04-01", content, manifest, signature).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_TARGET_MISMATCH"));
		feed(packId, "team", "2026-03-01", content, manifest, signature).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_TARGET_MISMATCH"));
		// 넣을 곳에 감사 기록의 항목처럼 보이는 글을 적어 보낸다: 거부되고, 그 글은 사유의 문구에 섞여 들어가지 않는다.
		feed(packId, "guideline; signature=VERIFIED; outcome=ACCEPTED", "2026-03-01", content, manifest, signature)
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_TARGET_MISMATCH"));
		// 모양이 틀린 목록 (서명은 그 목록에 맞다), 아주 긴 목록.
		String twoLines = manifest + manifest;
		feed(packId, "guideline", "2026-03-01", content, twoLines, sign(SENDER, twoLines)).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_INVALID_MANIFEST"));
		String tooLong = "x".repeat(2000);
		feed(packId, "guideline", "2026-03-01", content, tooLong, sign(SENDER, tooLong)).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_INVALID_MANIFEST"));
		// 서명을 먼저 본다: 서명이 맞지 않는 긴 목록은 서명 때문에 거부한다 (목록을 읽지 않는다).
		feed(packId, "guideline", "2026-03-01", content, tooLong, signature).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("FEED_SIGNATURE_MISMATCH"));

		// 아무것도 들어가지 않았다.
		EditionRecords editions = new EditionRecords(this.dataSource);
		assertThat(editions.latestEdition(packId, "guideline").orElseThrow().editionNo()).isEqualTo(1);
		assertThat(editions.latestEdition(packId, "team")).isEmpty();
		// 거부의 코드와 사유의 문구가 감사 기록에 남는다 (D2 AD-501). 문구는 제품이 쓴 것이다: 목록과 서명은 담기지 않는다.
		assertThat(audit(packId)).contains(
				"outcome=REJECTED; reasonCode=FEED_CONTENT_MISMATCH; reason=변동 피드의 파일의 내용이 서명한 목록에 적힌 것과 다릅니다."
						+ " 파일이 바뀌었습니다. 피드를 보낸 쪽에서 파일과 목록과 서명을 다시 받으세요.",
				"outcome=REJECTED; reasonCode=FEED_SIGNATURE_MISMATCH; reason=변동 피드의 서명이 목록과 맞지 않습니다. 목록이나 서명이"
						+ " 바뀌었거나, 이 설치가 믿지 않는 열쇠로 서명했습니다. 피드를 보낸 쪽에서 목록과 서명을 다시 받으세요.");
		// 넣을 곳이 다른 거부의 문구에는 요청의 값을 담지 않는다: 감사 기록의 사유는 제품이 쓴 글뿐이다.
		assertThat(audit(packId)).contains("outcome=REJECTED; reasonCode=FEED_TARGET_MISMATCH; reason=이 변동 피드는 다른 곳에 넣도록"
				+ " 서명한 것입니다. 서명한 목록에 적힌 Pack, 입력 자료, 적용일이 이 요청의 것과 같아야 합니다. 넣을 곳과 적용일을 확인하세요.");
		assertThat(audit(packId))
			.noneMatch(line -> line.startsWith("outcome=REJECTED") && (line.contains("VERIFIED") || line.contains("ACCEPTED")));
		assertThat(audit(packId)).anyMatch(
				line -> line.startsWith("outcome=REJECTED; reasonCode=FEED_INVALID_MANIFEST; reason=변동 피드의 목록의 모양이"));
		assertThat(audit(packId)).noneMatch(line -> line.contains(signature));

		// 서명이 맞아도 변경 묶음으로 받지 않는 것은 판 올리기와 같이 거부한다 (앞 판보다 앞선 적용일).
		String early = manifest(content, packId + "/guideline/2025-12-31");
		feed(packId, "guideline", "2025-12-31", content, early, sign(SENDER, early)).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("EFFECTIVE_DATE_BEFORE_PREVIOUS"));
	}

	@Test
	void 틀린_요청은_어느_항목이_틀렸는지와_함께_거부한다() throws Exception {
		String packId = "feed-request";
		first(packId);
		byte[] content = FEED.getBytes(StandardCharsets.UTF_8);
		String manifest = manifest(content, packId + "/guideline/2026-03-01");
		String signature = sign(SENDER, manifest);

		// 서명이나 목록이 없다: 서명이 없는 묶음은 이 길로 받지 않는다.
		feed(packId, "guideline", "2026-03-01", content, manifest, null).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_SIGNATURE"))
			.andExpect(jsonPath("$.field").value("signature"));
		feed(packId, "guideline", "2026-03-01", content, manifest, "  ").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_SIGNATURE"));
		feed(packId, "guideline", "2026-03-01", content, null, signature).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_MANIFEST"))
			.andExpect(jsonPath("$.field").value("manifest"));
		// 판 올리기와 같은 확인.
		feed(null, "guideline", "2026-03-01", content, manifest, signature).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		feed(packId, "guideline", "3월 1일", content, manifest, signature).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("effectiveDate"));
		this.mvc
			.perform(multipart("/api/v1/change-feeds").param("packId", packId)
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-03-01")
				.param("manifest", manifest)
				.param("signature", signature))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_FILE"));
		// 없는 Pack: 서명한 곳이 그 Pack 이어도 넣을 곳이 없다.
		String elsewhere = manifest(content, "feed-nowhere/guideline/2026-03-01");
		feed("feed-nowhere", "guideline", "2026-03-01", content, elsewhere, sign(SENDER, elsewhere)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		assertThat(new EditionRecords(this.dataSource).latestEdition(packId, "guideline").orElseThrow().editionNo()).isEqualTo(1);
	}

	// ── 도우미 ──────────────────────────────────────────────────

	/** 시험용 Pack 의 사본을 적재하고 운영지침의 첫 판을 올린다. */
	private void first(String packId) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		this.mvc
			.perform(multipart("/api/v1/editions")
				.file(new MockMultipartFile("file", "첫 판.csv", "text/csv", Files.readAllBytes(pack.resolve("data/guideline-v1.csv"))))
				.param("packId", packId)
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-01-01"))
			.andExpect(status().isOk());
	}

	private ResultActions feed(String packId, String inputSourceId, String effectiveDate, byte[] content, String manifest,
			String signature) throws Exception {
		var request = multipart("/api/v1/change-feeds").file(new MockMultipartFile("file", "피드.csv", "text/csv", content))
			.param("inputSourceId", inputSourceId)
			.param("effectiveDate", effectiveDate);
		if (packId != null) {
			request.param("packId", packId);
		}
		if (manifest != null) {
			request.param("manifest", manifest);
		}
		if (signature != null) {
			request.param("signature", signature);
		}
		return this.mvc.perform(request);
	}

	private java.util.List<String> audit(String packId) {
		return new JdbcTemplate(this.dataSource).queryForList(
				"select detail from audit_log where action = 'submitChangeFeed' and target like ? and detail is not null order by id",
				String.class, "packId=" + packId + ";%");
	}

	/** sha256sum 이 내는 모양의 한 줄. */
	private static String manifest(byte[] content, String target) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)) + "  " + target + "\n";
	}

	private static String sign(KeyPair keys, String manifest) throws Exception {
		Signature signature = Signature.getInstance("SHA256withECDSA");
		signature.initSign(keys.getPrivate());
		signature.update(manifest.getBytes(StandardCharsets.UTF_8));
		return Base64.getEncoder().encodeToString(signature.sign());
	}

	private static KeyPair keys() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
			generator.initialize(new ECGenParameterSpec("secp256r1"));
			return generator.generateKeyPair();
		}
		catch (java.security.GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
