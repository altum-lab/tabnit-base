package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * B-32: 서명을 요구하는 설치 (설치 설정 tabnit.pack-signature.required=true)는 서명이 없는 Pack 을 거부한다 (D2 AD-490).
 *
 * <p>열쇠는 시험을 돌릴 때마다 새로 만든다. 모든 이름은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PackSignatureRequiredApiTests {

	private static final Path PACKS = createPacksDirectory();

	private static final KeyPair KEYS = PackSignatureApiTests.newKeyPair();

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("tabnit.packs-dir", PACKS::toString);
		// PEM 으로도 받는다.
		registry.add("tabnit.pack-signature.public-keys", () -> "-----BEGIN PUBLIC KEY-----\n"
				+ Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n");
		registry.add("tabnit.pack-signature.required", () -> "true");
	}

	@Test
	void 서명이_없는_Pack은_거부하고_까닭을_감사_기록에_남기며_서명한_Pack은_받는다() throws Exception {
		MockMvc mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		Path pack = PackCopies.copyInto(PACKS, "psr-pack", text -> text);
		long mark = this.audit.lastId();

		load(mvc, "psr-pack").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")))
			.andExpect(jsonPath("$.problems[0].message", containsString("서명")));

		assertThat(this.audit.after(mark).stream().filter(row -> "loadPack".equals(row.action())).toList().get(1).detail())
			.isEqualTo("rejected=SIGNATURE; signature=UNSIGNED");

		PackSignatureApiTests.sign(pack, KEYS);
		load(mvc, "psr-pack").andExpect(status().isOk()).andExpect(jsonPath("$.outcome", is("LOADED")));
	}

	private static ResultActions load(MockMvc mvc, String packId) throws Exception {
		return mvc.perform(post("/api/v1/pack-loads").with(user("psr-admin").roles(TestRoles.ADMIN_NAMES)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"packId\":\"" + packId + "\"}"));
	}

	private static Path createPacksDirectory() {
		try {
			return Files.createTempDirectory("tabnit-pack-signature-required").toRealPath();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
