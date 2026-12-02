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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 소스 하나의 수집을 한 번 돌린다: 읽어 오고, 바뀐 것만 넣고, 이력에 남긴다 (카드 C-26, D7 "수집의 예약과 증분",
 * D2 AD-499). 예약이 돌리는 것과 사람이 지금 돌리는 것이 같은 길이다.
 *
 * <p>순서를 잡는다. 밖의 시스템에서 읽는 것, 두 표를 견줘 바뀐 행을 고르는 것, 이력을 저장하는 것은 connect 가 한다.
 * 읽은 것을 판으로 넣는 것은 파일로 올린 것과 같은 길 ({@link EditionsController#submitted})이 한다. 여기서는 connect 가
 * 모르는 것 (Pack, 입력 자료의 매핑과 키 열, 변경 묶음의 표시)을 이어 준다. 지금이 언제인지는 부르는 쪽이 준다.
 */
class SourceCollectionRuns {

	private static final Logger log = LoggerFactory.getLogger(SourceCollectionRuns.class);

	/** 예약이 돌린 수집의 행위자. 사용자의 아이디에는 쌍점을 쓸 수 없으므로 사용자와 겹치지 않는다. */
	static final String SCHEDULER = "system:scheduler";

	/** 감사 기록에 남기는 기능의 이름. 예약이 돌린 수집은 요청이 아니므로 규격의 operationId 가 아니다. */
	static final String SCHEDULED_ACTION = "runScheduledCollection";

	/** 변경 묶음에서 지우는 행의 표시 (D6 "변경 묶음", D2 AD-494). */
	private static final String REMOVE_MARK = "REMOVE";

	private final TableCollector collector;

	private final CollectionRuns runs;

	private final PackDefinitions packs;

	private final EditionsController editions;

	private final AuditLog audit;

	private final ZoneId zone;

	/** 지금 수집이 돌고 있는 소스. 같은 소스의 수집은 한 번에 하나만 돈다. */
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
	 * 예약이 돌리는 수집. 감사 기록에 하기 전과 뒤의 두 줄을 남긴다: 하기 전의 줄을 남기지 못하면 돌리지 않는다.
	 *
	 * @param now 지금. 예약을 보는 쪽이 준다. 수집의 때이고, 그 날 (설치 설정의 시간대)이 적용일이다
	 */
	CollectionRun scheduled(Source source, Instant now) {
		String target = "sourceId=" + source.id();
		long started = this.audit.record(
				new AuditEntry(now, SCHEDULER, SCHEDULED_ACTION, target, null, AuditOutcome.STARTED, null, null, null));
		CollectionRun run = run(source, CollectionRun.Trigger.SCHEDULED, SCHEDULER, now);
		boolean done = run.outcome() == CollectionRun.Outcome.ACCEPTED || run.outcome() == CollectionRun.Outcome.UNCHANGED;
		this.audit.record(new AuditEntry(now, SCHEDULER, SCHEDULED_ACTION, target, null,
				done ? AuditOutcome.SUCCESS : AuditOutcome.FAILED, null, detail(run), started));
		return run;
	}

	/** 감사 기록의 세부: 결과, 넣은 법, 건수, 생긴 판, 까닭의 코드. 읽어 온 값은 적지 않는다. */
	static String detail(CollectionRun run) {
		StringBuilder detail = new StringBuilder("outcome=" + run.outcome().name());
		if (run.mode() != null) {
			detail.append("; mode=").append(run.mode().name());
		}
		if (run.rowCount() != null) {
			detail.append("; rows=").append(run.rowCount());
		}
		if (run.incrementCount() != null) {
			detail.append("; increment=").append(run.incrementCount());
		}
		if (run.editionId() != null) {
			detail.append("; editionId=").append(run.editionId());
		}
		if (run.reasonCode() != null) {
			detail.append("; reasonCode=").append(run.reasonCode());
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
		if (!this.running.add(source.id())) {
			return this.runs.record(new CollectionRun(source.id(), 0, trigger, now, CollectionRun.Outcome.SKIPPED, null, null, null,
					null, null, "COLLECTION_BUSY", actor));
		}
		try {
			Result result;
			try {
				result = collect(source, now);
			}
			catch (RuntimeException e) {
				// 예상하지 못한 오류. 삼키지 않는다: 기록에 남기고 이력에 실패로 적는다. 문구는 이력에 싣지 않는다.
				log.error("소스 {} 의 수집이 오류로 끝났습니다", source.id(), e);
				result = Result.failed("COLLECTION_ERROR");
			}
			return this.runs.record(new CollectionRun(source.id(), 0, trigger, now, result.outcome(), result.mode(), result.rowCount(),
					result.incrementCount(), result.changeCount(), result.editionId(), result.reasonCode(), actor));
		}
		finally {
			this.running.remove(source.id());
		}
	}

	/**
	 * 사람이 적용일을 적어 읽어 와 판이 된 것 (collectSource)을 이력에 남기고, 그 표를 마지막으로 읽은 표로 둔다: 다음
	 * 수집이 이것과 견준다.
	 *
	 * @param table 읽어 온 표. REST API 의 소스면 null
	 */
	void collected(Source source, CollectedTable table, EditionSubmissionResponse answer, String actor, Instant now) {
		boolean accepted = "ACCEPTED".equals(answer.outcome());
		// 전체 판이다: 엔진이 표 전체를 봤다.
		if (table != null) {
			this.runs.keepTable(source.id(), table, now);
		}
		this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.MANUAL, now,
				accepted ? CollectionRun.Outcome.ACCEPTED : CollectionRun.Outcome.UNCHANGED, CollectionRun.Mode.FULL,
				table == null ? null : table.rows().size(), null, answer.changes().size(), accepted ? answer.editionId() : null, null,
				actor));
	}

	private record Result(CollectionRun.Outcome outcome, CollectionRun.Mode mode, Integer rowCount, Integer incrementCount,
			Integer changeCount, String editionId, String reasonCode) {

		static Result failed(String reasonCode) {
			return new Result(CollectionRun.Outcome.FAILED, null, null, null, null, null, reasonCode);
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
			return this.collector.collectDocument(source.definition(), document -> submit(packId, inputSourceId, name + ".json",
					document, date, EditionKind.FULL, null, null, null, null, source, now));
		}
		catch (CollectionRejectedException e) {
			return Result.failed("COLLECTION_" + e.code());
		}
	}

	/** 읽어 온 표를 넣는다: 마지막으로 읽은 표와 견줄 수 있으면 바뀐 행만 변경 묶음으로, 아니면 표 전체를 전체 판으로. */
	private Result table(Source source, MappingDefinition mapping, CollectedTable table, LocalDate date, Instant now) {
		String packId = source.definition().packId();
		String inputSourceId = source.definition().inputSourceId();
		String fileName = source.definition().name() + ".csv";
		int rows = table.rows().size();
		Optional<TableChanges.Increment> increment = this.runs.lastTable(source.id())
			.flatMap(last -> TableChanges.between(last, table, mapping.itemKeyColumns(), EditionKind.CHANGE_COLUMN, REMOVE_MARK));
		if (increment.isEmpty()) {
			return submit(packId, inputSourceId, fileName, table.toCsv(), date, EditionKind.FULL, CollectionRun.Mode.FULL, rows, null,
					table, source, now);
		}
		if (increment.get().count() == 0) {
			// 바뀐 것이 없다. 넣을 것이 없으므로 판 올리기를 부르지 않는다.
			return new Result(CollectionRun.Outcome.UNCHANGED, CollectionRun.Mode.INCREMENT, rows, 0, 0, null, null);
		}
		return submit(packId, inputSourceId, fileName, increment.get().bundle().toCsv(), date, EditionKind.PARTIAL,
				CollectionRun.Mode.INCREMENT, rows, increment.get().count(), table, source, now);
	}

	private Result submit(String packId, String inputSourceId, String fileName, byte[] content, LocalDate date, EditionKind kind,
			CollectionRun.Mode mode, Integer rows, Integer incrementCount, CollectedTable table, Source source, Instant now) {
		CollectionRun.Mode how = mode == null ? CollectionRun.Mode.FULL : mode;
		EditionSubmissionResponse answer;
		try {
			answer = this.editions.submitted(packId, inputSourceId, fileName, content, date, kind);
		}
		catch (EditionRejectedException e) {
			return new Result(CollectionRun.Outcome.REJECTED, how, rows, incrementCount, null, null, e.reasonCode());
		}
		boolean accepted = "ACCEPTED".equals(answer.outcome());
		// 받아들여진 뒤에만 마지막으로 읽은 표를 바꾼다. 전체 판은 엔진이 표 전체를 본 것이라 늘 바꾼다 (건너뛴 행이 있어도
		// 엔진이 그 표에 대해 정한 것이다: 다음 전체 판에서도 같다). 변경 묶음은 담은 행이 모두 들어갔을 때만 바꾼다: 건너뛴
		// 행이나 격리된 행이 있으면 그 행이 다음 수집의 묶음에 다시 담겨야 한다 (바꾸면 "이미 넣은 것"이 되어 다시 오지 않는다).
		if (table != null && (kind == EditionKind.FULL || clean(answer))) {
			this.runs.keepTable(source.id(), table, now);
		}
		return new Result(accepted ? CollectionRun.Outcome.ACCEPTED : CollectionRun.Outcome.UNCHANGED, how, rows, incrementCount,
				answer.changes().size(), accepted ? answer.editionId() : null, null);
	}

	/** 읽어 온 것이 모두 들어갔는가: 알림 (건너뛴 행, 부딪친 값)과 격리된 행이 없다. */
	private static boolean clean(EditionSubmissionResponse answer) {
		return answer.notices().isEmpty() && answer.quarantinedRows().isEmpty();
	}
}
