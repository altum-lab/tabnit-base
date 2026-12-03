package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.ChangeFeedRejectedException;
import com.altumlab.tabnit.link.ChangeFeedSignature;
import com.altumlab.tabnit.link.EditionKind;
import java.security.PublicKey;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 서명이 붙은 변동 피드를 받는다 (규격의 submitChangeFeed. D7 5절 "변동 피드", D2 AD-467, AD-472, AD-497).
 *
 * <p>변동 피드는 서명이 붙은 변경 묶음이다. 서명을 검증하는 것과 묶음을 넣는 것은 link 가 한다: 여기서는 받고, 확인하고,
 * 넘기고, 돌려준다. 서명은 반드시 있어야 한다. 서명이 맞으면 판 올리기의 변경 묶음과 같은 길로 넣고 같은 답을 준다.
 * 판 올리기 권한이 있는 사람만 한다 (보안 구성이 막는다).
 */
@RestController
class ChangeFeedsController {

	static final String PATH = "/api/v1/change-feeds";

	/** 목록과 서명을 읽을 때의 한도 (바이트). link 의 한도보다 조금 크게 읽어, 넘은 것을 link 가 알아보고 거부하게 한다. */
	private static final int READ_LIMIT = 4096;

	/** 변동 피드의 서명을 검증할 공개 열쇠. 설치 설정에서 읽은 것이다. */
	record TrustedKeys(List<PublicKey> keys) {

		TrustedKeys {
			keys = List.copyOf(keys);
		}
	}

	private final EditionsController editions;

	private final TrustedKeys trusted;

	ChangeFeedsController(EditionsController editions, TrustedKeys trusted) {
		this.editions = editions;
		this.trusted = trusted;
	}

	@PostMapping(path = PATH, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Audited(action = "submitChangeFeed", params = { "packId", "inputSourceId", "effectiveDate" })
	EditionSubmissionResponse submit(@RequestParam(required = false) String packId,
			@RequestParam(required = false) String inputSourceId, @RequestParam(required = false) String effectiveDate,
			@RequestParam(required = false) MultipartFile file, jakarta.servlet.http.HttpServletRequest request) {
		LocalDate date = EditionsController.effectiveDate(packId, inputSourceId, effectiveDate);
		byte[] content = EditionsController.content(file);
		// 목록과 서명은 글자 값으로도, 파일 부분으로도 받는다 (보내는 쪽은 둘을 파일로 갖고 있다). 파일 부분이면 바이트가
		// 그대로 온다: 끝의 줄바꿈이 떨어지거나 바뀌지 않는다.
		byte[] manifest = proof(request, "manifest");
		byte[] signatureBytes = proof(request, "signature");
		String signature = signatureBytes == null ? null : new String(signatureBytes, java.nio.charset.StandardCharsets.ISO_8859_1);
		if (manifest == null || manifest.length == 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_MANIFEST", "manifest",
					"목록이 없습니다. manifest 에 피드를 보낸 쪽이 준 목록 (한 줄: 파일의 SHA-256, 빈칸 둘, Pack/입력 자료/적용일)을"
							+ " 넣어 다시 보내세요.");
		}
		if (signature == null || signature.isBlank()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_SIGNATURE", "signature",
					"서명이 없습니다. 변동 피드는 서명이 있어야 받습니다. signature 에 피드를 보낸 쪽이 준 서명을 넣어 다시 보내세요."
							+ " 서명이 없는 변경 묶음은 판 올리기로 넣습니다.");
		}
		try {
			// 길이와 모양은 link 가 본다: 보는 차례 (열쇠, 서명, 목록의 모양, 내용, 넣을 곳)가 한 곳에 있다.
			ChangeFeedSignature.verify(this.trusted.keys(), manifest, signature, content, packId, inputSourceId, date);
		}
		catch (ChangeFeedRejectedException e) {
			// 서명 때문에 받지 않는다. 아무것도 넣지 않았다. 거부의 코드와 사유의 문구를 감사 기록에 남긴다 (D2 AD-501).
			// 문구는 link 가 기록에 남기라고 준 것이다: 목록, 서명, 파일의 내용도, 요청이 보낸 값 (넣을 곳)도 담기지 않는다.
			// 요청의 값이 섞이면 기록의 다른 항목처럼 보이는 글을 끼워 넣을 수 있다. 넣을 곳은 target 에 따로 남는다.
			AuditTrail.detail("outcome", "REJECTED");
			AuditTrail.detail("reasonCode", "FEED_" + e.code());
			AuditTrail.detail("reason", e.recordedReason());
			throw new EditionRejectedException("FEED_" + e.code(), null, false, e.getMessage());
		}
		AuditTrail.detail("signature", "VERIFIED");
		return this.editions.submitted(packId, inputSourceId, EditionsController.fileName(file), content, date,
				EditionKind.PARTIAL);
	}

	/**
	 * 요청에서 목록이나 서명을 읽는다: 글자 값이면 그 글자의 UTF-8 바이트, 파일 부분이면 그 바이트 그대로다. 없으면 null.
	 * 한도보다 긴 것은 한도의 바로 위까지만 읽는다 (link 가 너무 길다고 거부한다).
	 */
	private static byte[] proof(jakarta.servlet.http.HttpServletRequest request, String name) {
		String text = request.getParameter(name);
		if (text != null) {
			String kept = text.length() > READ_LIMIT ? text.substring(0, READ_LIMIT) : text;
			return kept.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
		if (request instanceof org.springframework.web.multipart.MultipartHttpServletRequest multipart) {
			MultipartFile part = multipart.getFile(name);
			if (part != null) {
				try (java.io.InputStream in = part.getInputStream()) {
					return in.readNBytes(READ_LIMIT);
				}
				catch (java.io.IOException e) {
					throw new IllegalStateException("올린 " + name + " 을(를) 읽지 못했습니다.", e);
				}
			}
		}
		return null;
	}
}
