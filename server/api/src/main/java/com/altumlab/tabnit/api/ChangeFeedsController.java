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

	/** 목록과 서명의 길이의 한도 (바이트, 글자). 한 줄과 서명 하나다. */
	private static final int MAX_PROOF_LENGTH = 1024;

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
			@RequestParam(required = false) MultipartFile file, @RequestParam(required = false) String manifest,
			@RequestParam(required = false) String signature) {
		LocalDate date = EditionsController.effectiveDate(packId, inputSourceId, effectiveDate);
		byte[] content = EditionsController.content(file);
		if (manifest == null || manifest.isEmpty()) {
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
			if (manifest.length() > MAX_PROOF_LENGTH || signature.length() > MAX_PROOF_LENGTH) {
				// 한 줄과 서명 하나다. 아주 긴 것은 읽지 않고 모양이 틀린 것으로 본다.
				throw new ChangeFeedRejectedException(manifest.length() > MAX_PROOF_LENGTH ? "INVALID_MANIFEST" : "SIGNATURE_MISMATCH",
						"변동 피드의 목록이나 서명이 너무 깁니다. 목록은 한 줄이고 서명은 하나입니다. 피드를 보낸 쪽에서 다시 받으세요.");
			}
			ChangeFeedSignature.verify(this.trusted.keys(), manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8), signature,
					content, packId, inputSourceId, date);
		}
		catch (ChangeFeedRejectedException e) {
			// 서명 때문에 받지 않는다. 아무것도 넣지 않았다. 거부의 코드를 감사 기록에 남긴다 (사유의 문구는 코드마다 정해져 있다).
			AuditTrail.detail("outcome", "REJECTED");
			AuditTrail.detail("reasonCode", "FEED_" + e.code());
			throw new EditionRejectedException("FEED_" + e.code(), null, false, e.getMessage());
		}
		AuditTrail.detail("signature", "VERIFIED");
		return this.editions.submitted(packId, inputSourceId, EditionsController.fileName(file), content, date,
				EditionKind.PARTIAL);
	}
}
