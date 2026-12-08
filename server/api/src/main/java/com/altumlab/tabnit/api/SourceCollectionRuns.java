package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditEntry;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.connect.CollectedTable;
import com.altumlab.tabnit.connect.CollectionRejectedException;
import com.altumlab.tabnit.connect.CollectionRun;
import com.altumlab.tabnit.connect.CollectionRuns;
import com.altumlab.tabnit.connect.Source;
import com.altumlab.tabnit.connect.SourceKind;
import com.altumlab.tabnit.connect.TableChanges;
import com.altumlab.tabnit.connect.TableCollector;
import com.altumlab.tabnit.link.EditionKind;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 소스 하나의 수집을 한 번 돌린다: 읽어 오고, 바뀐 것만 넣고, 이력에 남긴다 (카드 C-26, D7 "수집의 예약과 증분",
 * D2 AD-499). 예약이 돌리는 것과 사람이 지금 돌리는 것이 같은 길이다.
 *
 * <p>순서를 잡는다. 밖의 시스템에서 읽는 것, 두 표를 견줘 바뀐 행을 고르고 미룰 행을 가리는 것, 이력과 마지막으로 읽어 넣은
 * 표를 저장하는 것은 connect 가 한다. 읽은 것을 판으로 넣는 것은 파일로 올린 것과 같은 길
 * ({@link EditionsController#submitted})이 한다. 여기서는 connect 가 모르는 것 (Pack, 입력 자료의 매핑과 키 열, 변경 묶음의
 * 표시, 적용일)을 이어 준다. 지금이 언제인지는 부르는 쪽이 준다.
 */
class SourceCollectionRuns {

	private static final Logger log = LoggerFactory.getLogger(SourceCollectionRuns.class);

	/** 예약이 돌린 수집의 행위자. 사용자의 아이디에는 쌍점을 쓸 수 없으므로 사용자와 겹치지 않는다. */
	static final String SCHEDULER = "system:scheduler";

	/** 감사 기록에 남기는 기능의 이름. 예약이 돌린 수집은 요청이 아니므로 규격의 operationId 가 아니다. */
	static final String SCHEDULED_ACTION = "runScheduledCollection";

	/** 변경 묶음에서 지우는 행의 표시 (D6 "변경 묶음", D2 AD-494). */
	private static final String REMOVE_MARK = "REMOVE";

	/** 판은 들어갔는데 마지막으로 읽어 넣은 표를 바꾸지 못했다. 다음 수집이 같은 행을 다시 담는다 (엔진에는 바뀌는 것이 없다). */
	private static final String LAST_TABLE_NOT_KEPT = "LAST_TABLE_NOT_KEPT";

	private final TableCollector collector;

	private final CollectionRuns runs;

	private final PackDefinitions packs;

	private final EditionsController editions;

	private final AuditLog audit;

	private final ZoneId zone;

	/** 지금 수집이 돌고 있는 소스. 같은 소스의 수집은 한 번에 하나만 돈다: 견주기부터 표를 바꾸기까지가 한 덩어리다. */
	private final Set<String> running = ConcurrentHashMap.newKeySet();

	SourceCollectionRuns(TableCollector collector, CollectionRuns runs, PackDefinitions packs, EditionsController editions,
			AuditLog audit, ZoneId zone) {
		this.collector = collector;
		this.runs = runs;
		this.packs = packs;
		this.editions = editions;
		this.audit = audit;
		this.zone = zone;
	}

	/**
	 * 그 소스의 다른 수집이 돌고 있지 않을 때만 일을 한다. 사람이 적용일을 적어 읽어 오는 수집 (collectSource)도 이 길을
	 * 지난다: 예약 수집과 겹쳐 돌면 마지막으로 읽어 넣은 표가 엔진의 것과 어긋난다.
	 *
	 * @return 일의 결과. 다른 수집이 돌고 있으면 비어 있다 (일을 하지 않았다)
	 */
	<T> Optional<T> exclusively(String sourceId, Supplier<T> work) {
		if (!this.running.add(sourceId)) {
			return Optional.empty();
		}
		try {
			return Optional.of(work.get());
		}
		finally {
			this.running.remove(sourceId);
		}
	}

	/**
	 * 예약이 돌리는 수집. 감사 기록에 하기 전과 뒤의 두 줄을 남긴다: 하기 전의 줄을 남기지 못하면 돌리지 않는다.
	 *
	 * @param now 지금. 예약을 보는 쪽이 준다. 수집의 때이고, 그 날 (설치 설정의 시간대)이 적용일이다
	 */
	CollectionRun scheduled(Source source, Instant now) {
		String target = "sourceId=" + source.id();
		long started = this.audit.record(
				new AuditEntry(now, SCHEDULER, SCHEDULED_ACTION, target, null, AuditOutcome.STARTED, null, null, null));
		CollectionRun run;
		try {
			run = run(source, CollectionRun.Trigger.SCHEDULED, SCHEDULER, now);
		}
		catch (RuntimeException e) {
			// 이력을 남기지 못했다 (판은 들어갔을 수 있다). 하기 전의 줄만 남지 않게 닫는 줄을 남기고 다시 던진다.
			this.audit.record(new AuditEntry(now, SCHEDULER, SCHEDULED_ACTION, target, null, AuditOutcome.FAILED, null,
					"reasonCode=RUN_NOT_RECORDED; scheduledBy=" + source.scheduledBy(), started));
			throw e;
		}
		boolean done = run.outcome() == CollectionRun.Outcome.ACCEPTED || run.outcome() == CollectionRun.Outcome.UNCHANGED;
		// 예약이 돌린 수집은 누가 시킨 요청이 아니다: 누가 예약했는지를 함께 남긴다.
		this.audit.record(new AuditEntry(now, SCHEDULER, SCHEDULED_ACTION, target, null,
				done ? AuditOutcome.SUCCESS : AuditOutcome.FAILED, null, detail(run) + "; scheduledBy=" + source.scheduledBy(), started));
		return run;
	}

	/** 감사 기록의 세부: 결과, 넣은 법, 건수, 생긴 판, 까닭의 코드. 읽어 온 값은 적지 않는다. 차례가 정해져 있다. */
	static List<String[]> details(CollectionRun run) {
		List<String[]> details = new java.util.ArrayList<>();
		details.add(new String[] { "outcome", run.outcome().name() });
		if (run.mode() != null) {
			details.add(new String[] { "mode", run.mode().name() });
		}
		if (run.rowCount() != null) {
			details.add(new String[] { "rows", run.rowCount().toString() });
		}
		if (run.incrementCount() != null) {
			details.add(new String[] { "increment", run.incrementCount().toString() });
		}
		if (run.deferredCount() != null && run.deferredCount() > 0) {
			details.add(new String[] { "deferred", run.deferredCount().toString() });
		}
		if (run.editionId() != null) {
			details.add(new String[] { "editionId", run.editionId() });
		}
		if (run.reasonCode() != null) {
			details.add(new String[] { "reasonCode", run.reasonCode() });
		}
		return details;
	}

	private static String detail(CollectionRun run) {
		StringBuilder detail = new StringBuilder();
		for (String[] pair : details(run)) {
			detail.append(detail.isEmpty() ? "" : "; ").append(pair[0]).append('=').append(pair[1]);
		}
		return detail.toString();
	}

	/**
	 * 수집을 한 번 돌리고 이력에 남긴다. 읽어 오지 못했거나 판으로 받아들여지지 않은 것도 결과다: 예외로 내지 않고 기록으로
	 * 돌려준다. 그 소스의 다른 수집이 돌고 있으면 돌리지 않는다 (SKIPPED).
	 *
	 * @param actor 누가 돌렸는가
	 * @param now 수집의 때
	 */
	CollectionRun run(Source source, CollectionRun.Trigger trigger, String actor, Instant now) {
		Optional<Result> done = exclusively(source.id(), () -> {
			try {
				return collect(source, now);
			}
			catch (RuntimeException | Error e) {
				// 예상하지 못한 오류 (메모리가 모자란 것도 여기로 온다). 삼키지 않는다: 기록에 남기고 이력에 실패로 적는다.
				// 문구는 이력에 싣지 않는다. 이력에 남겨야 이 소스가 간격을 지켜 다시 돌고, 뒤의 소스가 막히지 않는다.
				// 판 올리기가 판을 넣은 뒤에 난 오류일 수 있다: 그때는 판의 기록과 감사 기록에 그 판이 있다.
				log.error("소스 {} 의 수집이 오류로 끝났습니다", source.id(), e);
				return Result.failed("COLLECTION_ERROR");
			}
		});
		Result result = done
			.orElseGet(() -> new Result(CollectionRun.Outcome.SKIPPED, null, null, null, null, null, null, "COLLECTION_BUSY"));
		return this.runs.record(new CollectionRun(source.id(), 0, trigger, now, result.outcome(), result.mode(), result.rowCount(),
				result.incrementCount(), result.changeCount(), result.deferred(), result.editionId(), result.reasonCode(), actor));
	}

	/**
	 * 사람이 적용일을 적어 읽어 와 판이 된 것 (collectSource)을 이력에 남기고, 그 표를 마지막으로 읽어 넣은 표로 둔다: 다음
	 * 수집이 이것과 견준다. 판은 이미 들어갔다: 여기서 남기지 못해도 그 요청을 실패로 만들지 않는다 (기록에 남긴다).
	 *
	 * @param table 읽어 온 표. REST API 의 소스면 null
	 * @param keyColumns 그 입력 자료의 매핑의 키 열
	 * @param date 그 판의 적용일
	 */
	void collected(Source source, CollectedTable table, List<String> keyColumns, EditionSubmissionResponse answer, LocalDate date,
			String actor, Instant now) {
		boolean accepted = "ACCEPTED".equals(answer.outcome());
		String reason = table == null ? null : keep(source, table, now, accepted ? date : null,
				accepted ? TableChanges.keysOf(table, keyColumns).orElse(null) : null);
		try {
			this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.MANUAL, now,
					accepted ? CollectionRun.Outcome.ACCEPTED : CollectionRun.Outcome.UNCHANGED, CollectionRun.Mode.FULL,
					table == null ? null : table.rows().size(), null, answer.changes().size(), null, accepted ? answer.editionId() : null,
					reason, actor));
		}
		catch (RuntimeException e) {
			log.error("소스 {} 에서 읽어 온 것은 판이 됐으나 수집의 이력에 남기지 못했습니다", source.id(), e);
		}
	}

	/**
	 * @param deferred 그 날 이미 넣은 행이라 미룬 행의 수. 변경 묶음으로 넣은 수집에만 있다
	 */
	private record Result(CollectionRun.Outcome outcome, CollectionRun.Mode mode, Integer rowCount, Integer incrementCount,
			Integer changeCount, Integer deferred, String editionId, String reasonCode) {

		static Result failed(String reasonCode) {
			return new Result(CollectionRun.Outcome.FAILED, null, null, null, null, null, null, reasonCode);
		}
	}

	private Result collect(Source source, Instant now) {
		String packId = source.definition().packId();
		String inputSourceId = source.definition().inputSourceId();
		Optional<PackDefinition> pack = this.packs.find(packId);
		if (pack.isEmpty()) {
			return Result.failed("PACK_NOT_FOUND");
		}
		Optional<MappingDefinition> mapping = pack.get().mappings().stream()
			.filter(one -> one.inputSourceId().equals(inputSourceId)).findFirst();
		if (mapping.isEmpty()) {
			return Result.failed("INPUT_SOURCE_NOT_FOUND");
		}
		boolean database = source.definition().kind() == SourceKind.DATABASE;
		// 종류가 늘면 여기서 컴파일이 멈춘다 (collectSource 와 같다).
		MappingFileFormat wanted = switch (source.definition().kind()) {
			case DATABASE -> MappingFileFormat.CSV;
			case REST_API -> MappingFileFormat.JSON;
		};
		if (mapping.get().fileFormat() != wanted) {
			return Result.failed("SOURCE_FORMAT_MISMATCH");
		}
		// 적용일은 수집이 돈 날이다 (설치 설정의 시간대).
		LocalDate date = LocalDate.ofInstant(now, this.zone);
		String name = source.definition().name();
		try {
			if (database) {
				return this.collector.collect(source.definition(), table -> table(source, mapping.get(), table, date, now));
			}
			// REST API 의 소스는 답한 바이트를 그대로 전체 판으로 넣는다: 견줘 고르는 것은 엔진이 한다.
			return this.collector.collectDocument(source.definition(), document -> {
				Submitted full = submit(packId, inputSourceId, name + ".json", document, date, EditionKind.FULL);
				return full.result(CollectionRun.Mode.FULL, null, null, null, null);
			});
		}
		catch (CollectionRejectedException e) {
			// 다른 읽어 오기가 자리를 다 쥐고 있어 못 돈 것은 돈 것이 아니다: 건너뜀으로 남겨 다음 주기에 다시 돈다 (같은
			// 소스가 겹친 때와 같다). 실패로 남기면 매일의 예약이 하루를 건너뛴다.
			if ("BUSY".equals(e.code())) {
				return new Result(CollectionRun.Outcome.SKIPPED, null, null, null, null, null, null, "COLLECTION_BUSY");
			}
			return Result.failed("COLLECTION_" + e.code());
		}
	}

	/** 읽어 온 표를 넣는다: 마지막으로 읽어 넣은 표와 견줄 수 있으면 바뀐 행만 변경 묶음으로, 아니면 표 전체를 전체 판으로. */
	private Result table(Source source, MappingDefinition mapping, CollectedTable table, LocalDate date, Instant now) {
		String packId = source.definition().packId();
		String inputSourceId = source.definition().inputSourceId();
		String fileName = source.definition().name() + ".csv";
		List<String> keyColumns = mapping.itemKeyColumns();
		int rows = table.rows().size();
		Optional<CollectionRuns.LastTable> last = this.runs.lastTable(source);
		// 같은 날 넣은 값을 같은 날 다시 고치는 묶음은 통째로 받아들여지지 않는다 (D3 "같은 날"). 그 날 이미 넣은 키의 행은
		// 묶음에서 빼 다음 날로 미룬다: 다른 행은 같은 날에도 들어간다.
		CollectedTable held = last.filter(kept -> date.equals(kept.deliveredDate())).map(CollectionRuns.LastTable::touchedKeys)
			.orElse(null);
		Optional<TableChanges.Increment> increment = last.flatMap(
				kept -> TableChanges.between(kept.table(), table, keyColumns, EditionKind.CHANGE_COLUMN, REMOVE_MARK, held));
		if (increment.isEmpty()) {
			// 마지막으로 읽어 넣은 표가 없거나 견줄 수 없다: 표 전체를 전체 판으로 넣는다.
			Submitted full = submit(packId, inputSourceId, fileName, table.toCsv(), date, EditionKind.FULL);
			String reason = full.rejected() ? null : keep(source, table, now, full.accepted() ? date : null,
					full.accepted() ? TableChanges.keysOf(table, keyColumns).orElse(null) : null);
			return full.result(CollectionRun.Mode.FULL, rows, null, null, reason);
		}
		TableChanges.Increment changes = increment.get();
		if (changes.count() == 0) {
			// 넣을 것이 없다 (바뀐 것이 없거나, 바뀐 것이 모두 미룬 행이다). 판 올리기를 부르지 않는다. 표는 그대로 둔다:
			// 미룬 행은 넣은 것이 아니다.
			return new Result(CollectionRun.Outcome.UNCHANGED, CollectionRun.Mode.INCREMENT, rows, 0, 0, changes.deferred(), null, null);
		}
		Submitted partial = submit(packId, inputSourceId, fileName, changes.bundle().toCsv(), date, EditionKind.PARTIAL);
		String reason = null;
		if (!partial.rejected()) {
			// 받아들여졌다: 묶음에 담은 행은 엔진이 본 것이다. 엔진이 그 가운데 건너뛴 행이 있어도 (그 판의 알림에 남는다)
			// 그것이 그 행에 대한 엔진의 판정이다: 표를 바꾼다. 바꾸지 않으면 표가 엔진의 것과 어긋나, 원천이 되돌아간 행이나
			// 지워진 행을 놓친다. 건너뛴 행은 원천에서 다시 바뀌거나 전체 판을 읽어 올 때 다시 온다.
			CollectedTable touched = partial.accepted() ? TableChanges.unionKeys(held, changes.deliveredKeys()) : null;
			reason = keep(source, changes.delivered(), now, partial.accepted() ? date : null, touched);
		}
		return partial.result(CollectionRun.Mode.INCREMENT, rows, changes.count(), changes.deferred(), reason);
	}

	/**
	 * 마지막으로 읽어 넣은 표를 바꾼다. 판은 이미 들어갔다: 바꾸지 못해도 수집을 실패로 만들지 않고 까닭의 코드로 알린다.
	 *
	 * @return 바꾸지 못했으면 그 코드. 바꿨으면 null
	 */
	private String keep(Source source, CollectedTable table, Instant now, LocalDate deliveredDate, CollectedTable touchedKeys) {
		try {
			this.runs.keepTable(source, table, now, deliveredDate, touchedKeys);
			return null;
		}
		catch (RuntimeException e) {
			log.error("소스 {} 에서 읽어 온 것은 들어갔으나 마지막으로 읽어 넣은 표를 바꾸지 못했습니다", source.id(), e);
			return LAST_TABLE_NOT_KEPT;
		}
	}

	/** 판 올리기의 결과. */
	private record Submitted(boolean accepted, boolean rejected, Integer changeCount, String editionId, String reasonCode) {

		Result result(CollectionRun.Mode mode, Integer rows, Integer incrementCount, Integer deferred, String keepReason) {
			CollectionRun.Outcome outcome = this.rejected ? CollectionRun.Outcome.REJECTED
					: this.accepted ? CollectionRun.Outcome.ACCEPTED : CollectionRun.Outcome.UNCHANGED;
			return new Result(outcome, mode, rows, incrementCount, this.changeCount, deferred, this.editionId,
					this.rejected ? this.reasonCode : keepReason);
		}
	}

	private Submitted submit(String packId, String inputSourceId, String fileName, byte[] content, LocalDate date, EditionKind kind) {
		try {
			EditionSubmissionResponse answer = this.editions.submitted(packId, inputSourceId, fileName, content, date, kind);
			boolean accepted = "ACCEPTED".equals(answer.outcome());
			return new Submitted(accepted, false, answer.changes().size(), accepted ? answer.editionId() : null, null);
		}
		catch (EditionRejectedException e) {
			return new Submitted(false, true, null, null, e.reasonCode());
		}
	}
}
