package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.QuarantineDecisionRejectedException;
import com.altumlab.tabnit.link.QuarantineRule;
import com.altumlab.tabnit.link.QuarantineRules;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 남긴 판정의 목록과 끄기 (규격의 listQuarantineRules, disableQuarantineRule. D7 5절 "남긴 판정", D2 AD-531, 카드 C-29).
 *
 * <p>판정을 남기는 것은 격리된 행을 판정할 때 한다 ({@link QuarantinedRowsController}). 어느 행에 적용할지와 끄는 일은 link
 * 가 한다. 여기서는 받고, 확인하고, 넘기고, 돌려준다. 끄는 것은 판 올리기 권한이 있는 사람만 한다 (보안 구성이 막는다).
 */
@RestController
class QuarantineRulesController {

	static final String PATH = "/api/v1/quarantine-rules";

	static final String UPDATES_PATH = "/api/v1/quarantine-rule-updates";

	private final QuarantineRules rules;

	private final PackDefinitions packs;

	private final Clock clock;

	QuarantineRulesController(QuarantineRules rules, PackDefinitions packs, Clock clock) {
		this.rules = rules;
		this.packs = packs;
		this.clock = clock;
	}

	/** 규격의 QuarantineRule. */
	record Rule(long id, String packId, String inputSourceId, String inputSourceLabel, String itemKey, String decision,
			String sourceRowId, String createdBy, Instant createdAt, boolean active, String disabledBy, Instant disabledAt,
			int appliedCount) {

		static Rule of(QuarantineRule rule, InputSourceLabels sources) {
			return new Rule(rule.id(), rule.packId(), rule.inputSourceId(), sources.label(rule.packId(), rule.inputSourceId()),
					rule.itemKey(), rule.decision().name(), rule.sourceRowId(), rule.createdBy(), rule.createdAt(), rule.active(),
					rule.disabledBy(), rule.disabledAt(), rule.appliedCount());
		}
	}

	/** 규격의 QuarantineRuleList. 순서는 link 가 준 그대로다 (최근에 남긴 것부터). */
	record ListResponse(String packId, int total, int offset, int limit, List<Rule> rules) {
	}

	@GetMapping(PATH)
	@Audited(action = "listQuarantineRules", params = "packId")
	ListResponse list(@RequestParam(required = false) String packId, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		PageRequest page = PageRequest.of(offset, limit);
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		Optional<PackDefinition> pack = packId.indexOf('\u0000') >= 0 ? Optional.empty() : this.packs.find(packId);
		if (pack.isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"그런 Pack 이 없습니다. Pack 의 식별자를 확인하세요.");
		}
		InputSourceLabels sources = new InputSourceLabels(this.packs, packId, pack);
		return new ListResponse(packId, this.rules.count(packId), page.offset(), page.limit(),
				this.rules.list(packId, page.offset(), page.limit()).stream().map(rule -> Rule.of(rule, sources)).toList());
	}

	@PostMapping(UPDATES_PATH)
	@Audited(action = "disableQuarantineRule")
	Rule update(@RequestBody Map<String, Object> body, Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 남긴 판정을 끄는 요청이 들어왔습니다");
		}
		// 정수만 받는다. 글자나 소수를 정수로 바꿔 받지 않는다.
		Object given = body.get("ruleId");
		long ruleId;
		if (given instanceof Integer number && number >= 1) {
			ruleId = number;
		}
		else if (given instanceof Long number && number >= 1) {
			ruleId = number;
		}
		else {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RULE_ID", "ruleId",
					"남긴 판정의 번호(ruleId)가 없거나 틀렸습니다. 목록이 준 id 를 수 그대로 넣어 다시 보내세요.");
		}
		AuditTrail.target("ruleId", String.valueOf(ruleId));
		// 끄는 것만 받는다: 다시 켜는 길은 없다 (같은 행을 다시 판정해 남긴다).
		if (!Boolean.FALSE.equals(body.get("active"))) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ACTIVE", "active",
					"남긴 판정은 끌 수만 있습니다. active 에 false 를 넣어 다시 보내세요. 다시 쓰려면 그 행을 다시 판정해 남기세요.");
		}
		QuarantineRule off;
		try {
			off = this.rules.disable(ruleId, authentication.getName(), this.clock.instant());
		}
		catch (QuarantineDecisionRejectedException e) {
			throw "RULE_NOT_FOUND".equals(e.code())
					? new ApiProblemException(HttpStatus.NOT_FOUND, "QUARANTINE_RULE_NOT_FOUND", "ruleId",
							"그런 남긴 판정이 없습니다. 목록을 새로 고쳐 번호를 확인하세요.")
					: new ApiProblemException(HttpStatus.CONFLICT, "QUARANTINE_RULE_ALREADY_DISABLED", "ruleId",
							"이미 꺼져 있는 남긴 판정입니다. 목록을 새로 고쳐 지금의 상태를 확인하세요.");
		}
		AuditTrail.target("packId", off.packId());
		Optional<PackDefinition> pack = this.packs.find(off.packId());
		return Rule.of(off, new InputSourceLabels(this.packs, off.packId(), pack));
	}

}
