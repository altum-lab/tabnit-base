package com.altumlab.tabnit.api;

import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.pack.PackLoads;
import com.altumlab.tabnit.pack.PackLoadPage;
import com.altumlab.tabnit.pack.PackLoadChangePage;
import org.springframework.web.bind.annotation.RequestParam;
import com.altumlab.tabnit.pack.PackLoadResult;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pack 을 적재하는 API. 규격은 docs/api/openapi.yaml 의 loadPack, 규칙은 D7 10절이다.
 *
 * <p>Pack 관리 권한이 있는 사람만 부를 수 있다. 그 확인은 보안 설정이 요청을 받기 전에 한다 (D7 2절).
 * 받고, 넘기고, 돌려준다. 읽고 검증하고 저장하는 것은 pack 이 한다.
 */
@RestController
class PackLoadsController {

	static final String PATH = "/api/v1/pack-loads";

	static final String FOLDERS_PATH = "/api/v1/pack-folders";

	static final String ROLLBACKS_PATH = "/api/v1/pack-rollbacks";

	static final String ARCHIVES_PATH = "/api/v1/pack-load-archives";

	private final PackLoading loading;

	private final PackDefinitions packs;

	private final PackLoads history;

	PackLoadsController(PackLoading loading, PackDefinitions packs, PackLoads history) {
		this.loading = loading;
		this.packs = packs;
		this.history = history;
	}

	/**
	 * 규격의 PackFolderList.
	 *
	 * @param configured 서버에 Pack 폴더가 정해져 있고 그 폴더가 있는가. 거짓이면 목록은 비어 있다
	 * @param approvalRequired 승인을 요구하는 설치인가 (D7 10절 "적재의 승인")
	 */
	record FolderList(boolean configured, boolean approvalRequired, List<Folder> folders) {
	}

	/** @param loaded 그 이름의 Pack 이 이미 적재되어 있는가 */
	record Folder(String packId, boolean loaded) {
	}

	/**
	 * 서버의 Pack 폴더에 놓인 폴더를 읽는다 (규격의 listPackFolders, D7 10절, D2 AD-416). Pack 관리 권한이 있는 사람만 부른다.
	 * 폴더 안을 읽어 검증하지 않는다: 이름과, 이미 적재됐는지만 준다. 서버의 폴더 경로를 담지 않는다.
	 */
	@GetMapping(FOLDERS_PATH)
	@Audited(action = "listPackFolders")
	FolderList folders() {
		java.util.TreeSet<String> loaded = new java.util.TreeSet<>(this.packs.packIds());
		List<Folder> folders = new java.util.ArrayList<>();
		// 쓸 수 있는지와 이름을 한 번에 본 것으로 답한다.
		PackLoading.Folders snapshot = this.loading.snapshot();
		for (String name : snapshot.folders()) {
			folders.add(new Folder(name, loaded.contains(name)));
		}
		return new FolderList(snapshot.configured(), this.loading.approvalRequired(), folders);
	}

	/** 규격의 PackLoadHistory. */
	record History(String packId, int total, int offset, int limit, List<Load> loads) {
	}

	/** 규격의 PackLoadRecord. */
	record Load(int seq, String outcome, String packVersion, String previousVersion, int formatVersion, String loadedAt,
			String loadedBy, int changeCount, String approvedBy, Integer rolledBackToSeq, boolean archived) {
	}

	/** 규격의 PackLoadChangeList. */
	record ChangeList(String packId, int seq, int total, int offset, int limit, List<Change> changes) {
	}

	/** 규격의 PackLoadChange. */
	record Change(int position, String kind, String name, String change, String field, String before, String after) {
	}

	/**
	 * Pack 의 적재 이력 (규격의 listPackLoads, D7 8절 "Pack 의 적재 이력", D2 AD-458). 무엇을 남기는지와 차례는 pack 이
	 * 정한다. 보기 권한이 있는 사람이 읽는다.
	 */
	@GetMapping(PATH)
	@Audited(action = "listPackLoads", params = "packId")
	History history(@RequestParam(required = false) String packId, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit) {
		requireLoaded(packId);
		PageRequest page = PageRequest.of(offset, limit);
		PackLoadPage found = this.history.history(packId, page.offset(), page.limit());
		return new History(packId, found.total(), page.offset(), page.limit(),
				found.loads()
					.stream()
					.map(load -> new Load(load.seq(), load.outcome().name(), load.packVersion(), load.previousVersion(),
							load.formatVersion(), load.loadedAt().toString(), load.loadedBy(), load.changeCount(),
							load.approvedBy(), load.rolledBackToSeq(), load.archived()))
					.toList());
	}

	/** 적재 하나에서 바뀐 것 (규격의 listPackLoadChanges). */
	@GetMapping("/api/v1/pack-load-changes")
	@Audited(action = "listPackLoadChanges", params = { "packId", "seq" })
	ChangeList changes(@RequestParam(required = false) String packId, @RequestParam(required = false) String seq,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		requireLoaded(packId);
		if (seq == null || !seq.matches("[0-9]{1,100}") || seq.matches("0+")) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SEQ", "seq",
					"적재의 차례(seq)가 없거나 틀렸습니다. 적재 이력이 준 seq (1 이상의 정수)를 그대로 넣어 다시 보내세요.");
		}
		// 아주 큰 수도 1 이상의 정수다: 그런 적재가 없는 것이다 (404).
		String digits = seq.replaceFirst("^0+", "");
		int number = digits.length() > 9 ? Integer.MAX_VALUE : Integer.parseInt(digits);
		PageRequest page = PageRequest.of(offset, limit);
		// 그런 적재가 있는지는 이력에서 본다: 바뀐 것이 없는 적재도 있다.
		PackLoadPage one = this.history.history(packId, 0, 1);
		if (number > one.total()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_LOAD_NOT_FOUND", "seq",
					"그런 적재가 없습니다. 적재 이력을 다시 받아 seq 를 확인하세요.");
		}
		PackLoadChangePage found = this.history.changes(packId, number, page.offset(), page.limit());
		return new ChangeList(packId, number, found.total(), page.offset(), page.limit(),
				found.changes()
					.stream()
					.map(change -> new Change(change.position(), change.kind().name(), change.name(), change.change().name(),
							change.field(), change.before(), change.after()))
					.toList());
	}

	private void requireLoaded(String packId) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		if (packId.indexOf('\u0000') >= 0 || this.packs.find(packId).isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + packId + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요.");
		}
	}

	@PostMapping(PATH)
	@Audited(action = "loadPack")
	PackLoadResponse load(@RequestBody Map<String, Object> request, org.springframework.security.core.Authentication authentication) {
		Object packId = request.get("packId");
		if (packId == null || "".equals(packId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"적재할 Pack 의 이름이 없습니다. packId 에 서버의 Pack 폴더에 있는 폴더의 이름을 넣어 다시 보내세요.");
		}
		// 글자가 아닌 값(수, 목록)은 글자로 바꿔 받지 않는다. 이름으로 받을 수 없는 값이다.
		String name = packId instanceof String text ? text : null;
		AuditTrail.target("packId", name);
		// 누가 적재했는지는 요청에서 받지 않는다: 로그인한 사람이다. 적재 이력에 남는다 (D2 AD-458).
		PackLoadResult result = this.loading.load(name, authentication == null ? null : authentication.getName());
		AuditTrail.detail("outcome", result.outcome().name());
		if (result.signatureVerified()) {
			// 서명한 Pack 을 검증해 받았다. 이 항목이 없는 적재는 서명이 없는 Pack 을 받은 것이다 (D2 AD-490).
			AuditTrail.detail("signature", "VERIFIED");
		}
		if (!result.warnings().isEmpty()) {
			// 감사 기록에는 경고의 수만 남긴다. 경고의 문구는 응답으로 간다.
			AuditTrail.detail("warnings", Integer.toString(result.warnings().size()));
		}
		return new PackLoadResponse(result.packId(), result.outcome().name(),
				result.warnings()
					.stream()
					.map(warning -> new PackLoadResponse.Warning(warning.file(), warning.item(), warning.message()))
					.toList());
	}

	/**
	 * 적재 이력의 앞의 적재로 되돌린다 (규격의 rollbackPack, D7 "앞의 버전으로 되돌리기", D2 AD-540, 카드 B-36).
	 * Pack 관리 권한이 있는 사람만 부른다. 되돌릴 수 있는지와 무엇이 바뀌는지는 pack 이 정한다.
	 */
	@PostMapping(ROLLBACKS_PATH)
	@Audited(action = "rollbackPack")
	PackLoadResponse rollback(@RequestBody Map<String, Object> request,
			org.springframework.security.core.Authentication authentication) {
		Object packId = request.get("packId");
		if (packId == null || "".equals(packId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"되돌릴 Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		String name = packId instanceof String text ? text : null;
		AuditTrail.target("packId", name);
		// 수가 아닌 값 (글자, 소수)과 1 보다 작은 수는 차례가 아니다.
		if (!(request.get("seq") instanceof Integer seq) || seq < 1) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SEQ", "seq",
					"되돌릴 적재의 차례(seq)가 없거나 틀렸습니다. 적재 이력이 준 seq (1 이상의 정수)를 그대로 넣어 다시 보내세요.");
		}
		AuditTrail.target("seq", Integer.toString(seq));
		// 누가 되돌렸는지는 요청에서 받지 않는다: 로그인한 사람이다. 적재 이력에 남는다.
		PackLoadResult result = this.loading.rollback(name, seq, authentication == null ? null : authentication.getName());
		AuditTrail.detail("outcome", result.outcome().name());
		return new PackLoadResponse(result.packId(), result.outcome().name(),
				result.warnings()
					.stream()
					.map(warning -> new PackLoadResponse.Warning(warning.file(), warning.item(), warning.message()))
					.toList());
	}

	/**
	 * 적재 하나의 보관한 정의 파일을 묶음 (zip)으로 내려받는다 (규격의 downloadPackLoadArchive, D7 "앞의 버전으로 되돌리기",
	 * D2 AD-542, 카드 B-37). Pack 관리 권한이 있는 사람만 부른다. 묶음은 pack 이 적재할 때 보관한 그대로다.
	 */
	@GetMapping(ARCHIVES_PATH)
	@Audited(action = "downloadPackLoadArchive", params = { "packId", "seq" })
	org.springframework.http.ResponseEntity<byte[]> archive(@RequestParam(required = false) String packId,
			@RequestParam(required = false) String seq) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		// 숫자만 받는다: 부호, 소수, 빈칸이 든 글자는 차례가 아니다. 아주 큰 수도 차례가 아니다.
		if (seq == null || !seq.matches("[1-9][0-9]{0,8}")) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SEQ", "seq",
					"적재의 차례(seq)가 없거나 틀렸습니다. 적재 이력이 준 seq (1 이상의 정수)를 그대로 넣어 다시 보내세요.");
		}
		com.altumlab.tabnit.pack.PackLoadArchive found = this.history.archive(packId, Integer.parseInt(seq))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_LOAD_ARCHIVE_NOT_FOUND", "seq",
					"그 적재의 보관한 정의 파일이 없습니다. 그런 적재가 없거나, 보관을 시작하기 전의 적재이거나, 적재할 때 보관하지"
							+ " 못했습니다. 적재 이력에서 보관한 적재를 확인하세요."));
		AuditTrail.detail("packVersion", found.packVersion());
		AuditTrail.detail("contentHash", found.contentHash());
		// 파일의 이름에는 Pack 의 식별자 (영어 소문자, 숫자, 붙임표)와 버전의 숫자와 점만 쓴다.
		String name = (PackLoading.isAcceptableName(packId) ? packId : "pack") + "-v"
				+ found.packVersion().replaceAll("[^0-9.]", "") + "-load" + found.seq() + ".zip";
		return org.springframework.http.ResponseEntity.ok()
			.header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
			.contentType(org.springframework.http.MediaType.parseMediaType("application/zip"))
			.body(found.content());
	}

}
