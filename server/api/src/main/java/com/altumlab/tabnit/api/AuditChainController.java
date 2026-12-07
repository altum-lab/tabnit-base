package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditChainCheck;
import com.altumlab.tabnit.common.AuditLog;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 감사 기록의 해시 체인을 검증하는 API (규격의 verifyAuditChain, D7 "감사 기록의 검증", D2 AD-445). 감사 보기 권한이 있는 사람만 부른다:
 * 역할은 {@link SecurityConfiguration} 이 확인한다.
 *
 * <p>검증은 common 이 한다. 여기서는 부르고 돌려준다. 어긋난 곳이 있어도 답은 200 이다: 검증이라는 일은 해냈다.
 * 무엇이 나왔는지는 감사 기록에 남는다.
 */
@RestController
class AuditChainController {

	static final String PATH = "/api/v1/audit-chain-check";

	private final AuditLog audit;

	AuditChainController(AuditLog audit) {
		this.audit = audit;
	}

	/** 규격의 AuditChainCheck. */
	record Response(boolean intact, long checkedCount, Long lastId, String lastHash, Long brokenId, String brokenReason,
			boolean signing, long signedCount, Long firstSignedId) {
	}

	@GetMapping(PATH)
	@Audited(action = "verifyAuditChain")
	Response verify() {
		AuditChainCheck check = this.audit.verify();
		AuditTrail.detail("intact", String.valueOf(check.intact()));
		AuditTrail.detail("checkedCount", String.valueOf(check.checkedCount()));
		AuditTrail.detail("signedCount", String.valueOf(check.signedCount()));
		if (!check.intact()) {
			AuditTrail.detail("brokenId", String.valueOf(check.brokenId()));
			AuditTrail.detail("brokenReason", check.brokenReason().name());
		}
		return new Response(check.intact(), check.checkedCount(), check.lastId(), check.lastHash(), check.brokenId(),
				check.brokenReason() == null ? null : check.brokenReason().name(), this.audit.signs(), check.signedCount(), check.firstSignedId());
	}
}
