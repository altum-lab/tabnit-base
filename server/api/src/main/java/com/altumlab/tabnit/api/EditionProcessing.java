package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.CoreStorageException;
import com.altumlab.tabnit.core.ImpactDirection;
import com.altumlab.tabnit.core.ImpactQuery;
import com.altumlab.tabnit.core.ImpactRequest;
import com.altumlab.tabnit.core.ImpactScope;
import com.altumlab.tabnit.core.UnknownImpactDirectionException;
import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.UnprocessedChangeEvents;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.ChangeFailureDetail;
import com.altumlab.tabnit.link.ChangeEvents;
import com.altumlab.tabnit.link.ChangeFailedStage;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.link.EditionIngest;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestResult;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.rules.ActionGeneration;
import com.altumlab.tabnit.rules.ActionGenerator;
import com.altumlab.tabnit.rules.MailDelivery;
import com.altumlab.tabnit.rules.ActionStorageException;
import com.altumlab.tabnit.rules.BasisEdition;
import com.altumlab.tabnit.rules.RuleChange;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

/**
 * 판을 투입하고 그 변동을 조치까지 잇는다 (D2 AD-44, AD-233 ~ AD-236).
 *
 * <p>순서만 잡는다: link 의 투입 → 변동 이벤트마다 core 의 영향 범위 계산 → rules 의 조치 생성과 저장 →
 * link 에 처리됨이나 실패로 표시. 계산과 판단은 각 모듈이 한다.
 *
 * <p>한 Pack 에서는 "투입과 그 변동의 처리"를 한 번에 하나만 한다. 결과는 투입한 차례로만 정해진다 (D2 AD-119).
 * 현재 시각은 여기서 읽어 엔진에 값으로 넘긴다.
 *
 * <p>잠금을 잡은 연결 하나를 쥔 채로 다른 연결로 일을 한다. 연결 풀에는 연결이 둘 이상 있어야 한다.
 * 판의 투입은 반드시 이 서비스로 한다: link 의 투입을 직접 부르면 처리 중인 변동과 섞인다.
 * 조치 생성은 트랜잭션 밖에서 부른다 (rules 가 자기 트랜잭션을 연다).
 */
class EditionProcessing {

	private static final Logger log = LoggerFactory.getLogger(EditionProcessing.class);

	/** 처리 결과를 변동 이벤트에 표시하지 못했다. 변동 이벤트에는 적히지 않고 돌려주는 결과에만 담는다. */
	static final String NOT_RECORDED = "NOT_RECORDED";

	/** Pack 마다 한 번에 하나만 하게 하는 잠금의 이름 앞머리. link 의 입력 자료 잠금과 겹치지 않는다. */
	private static final String LOCK_PREFIX = "tabnit:edition-processing:";

	private final DataSource dataSource;

	private final Clock clock;

	private final PackDefinitions packs;

	private final EditionIngest ingest;

	private final EditionRecords editions;

	private final ChangeEvents changeEvents;

	private final ImpactQuery impact;

	private final ActionGenerator actions;

	private final long maxFileBytes;

	/**
	 * 이 프로세스 안에서 Pack 마다 기다리게 하는 잠금. 정해진 수만 두고 Pack 의 식별자로 고른다: 없는 Pack 의
	 * 식별자가 아무리 들어와도 늘지 않는다. 다른 Pack 이 같은 잠금에 걸리면 서로 기다릴 뿐 결과는 같다.
	 */
	private final ReentrantLock[] localLocks = new ReentrantLock[64];

	/** 규칙의 작업 사본. 섀도로 걸린 것이 있는지와 그 규칙을 읽는다 (카드 B-41, D2 AD-569). */
	private final com.altumlab.tabnit.pack.RuleDrafts ruleDrafts;

	/** 섀도 평가의 기록. */
	private final com.altumlab.tabnit.rules.ShadowEvaluations shadows;

	/** 이 스레드가 지금 처리하고 있는 Pack. 겹쳐 부른 것을 알아보는 데 쓴다. */
	private final ThreadLocal<String> current = new ThreadLocal<>();

	EditionProcessing(DataSource dataSource, Clock clock) {
		this(dataSource, clock, EditionIngest.DEFAULT_MAX_FILE_BYTES);
	}

	/**
	 * @param maxFileBytes 받는 파일 크기의 한도 (바이트). 설치 설정에서 읽어 넘긴다
	 */
	EditionProcessing(DataSource dataSource, Clock clock, long maxFileBytes) {
		this(dataSource, clock, maxFileBytes, MailDelivery.NONE);
	}

	/**
	 * @param maxFileBytes 받는 파일 크기의 한도 (바이트). 설치 설정에서 읽어 넘긴다
	 * @param mailDelivery 조치를 만들 때 생기는 알림의 메일을 어떻게 다루는가. 설치 설정에서 읽어 넘긴다 (D2 AD-508)
	 */
	EditionProcessing(DataSource dataSource, Clock clock, long maxFileBytes, MailDelivery mailDelivery) {
		this.maxFileBytes = maxFileBytes;
		this.dataSource = Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
		this.clock = Objects.requireNonNull(clock, "시계는 반드시 있어야 합니다");
		this.packs = new PackDefinitions(dataSource);
		this.ingest = new EditionIngest(dataSource, maxFileBytes);
		this.editions = new EditionRecords(dataSource);
		this.changeEvents = new ChangeEvents(dataSource);
		this.impact = new ImpactQuery(dataSource);
		this.actions = new ActionGenerator(dataSource, mailDelivery);
		this.ruleDrafts = new com.altumlab.tabnit.pack.RuleDrafts(dataSource);
		this.shadows = new com.altumlab.tabnit.rules.ShadowEvaluations(dataSource);
		for (int i = 0; i < this.localLocks.length; i++) {
			this.localLocks[i] = new ReentrantLock();
		}
	}

	/** 받는 파일 크기의 한도 (바이트). */
	long maxFileBytes() {
		return this.maxFileBytes;
	}

	/**
	 * 파일을 올리지 않고 돌려 본다 (카드 C-17, D2 AD-440). 지금 올리면 어떻게 되는가를 link 에 묻는다.
	 * 아무것도 저장하지 않고 변동을 처리하지 않는다. 그 Pack 의 다른 올리기를 기다리지 않는다: 읽기만 한다.
	 *
	 * @throws ApiProblemException Pack 이나 입력 자료가 없거나 적용일이 받는 범위 밖일 때. 올릴 때와 같은 코드다
	 */
	com.altumlab.tabnit.link.IngestPreview preview(String packId, String inputSourceId, byte[] content,
			LocalDate effectiveDate) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(content, "파일의 내용은 반드시 있어야 합니다");
		Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
		if (effectiveDate.isBefore(LocalDate.of(1, 1, 1)) || effectiveDate.isAfter(LocalDate.of(9999, 12, 31))) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EDITION", "effectiveDate",
					"적용일은 0001-01-01 부터 9999-12-31 까지만 받습니다. 적용일을 확인해 다시 보내세요.");
		}
		PackDefinition pack = pack(packId);
		if (pack.mappings().stream().noneMatch(mapping -> mapping.inputSourceId().equals(inputSourceId))) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "INPUT_SOURCE_NOT_FOUND", "inputSourceId",
					"Pack " + packId + " 에 입력 자료 " + inputSourceId + " 가 없습니다. 입력 자료의 식별자를 확인하세요.");
		}
		return this.ingest.preview(pack, inputSourceId, content, effectiveDate, this.clock.instant());
	}

	/**
	 * 파일 하나를 새 판으로 투입하고, 이어서 그 Pack 의 처리되지 않은 변동 이벤트를 모두 처리한다.
	 *
	 * <p>판을 받아들인 뒤 변동의 처리를 시작하지 못하면 (저장소 오류 등) 예외를 던지지 않고 투입의 결과와 함께
	 * 그 사실을 돌려준다: 판은 이미 저장되어 있다.
	 *
	 * <p>투입이 받아들여지지 않으면 (내용이 같거나 거부) 변동을 처리하지 않는다. 앞서 실패해 남아 있던 변동은
	 * 다음에 받아들여진 투입이나 {@link #processPending} 에서 다시 시도된다.
	 *
	 * @param fileName 받은 파일의 이름. 없으면 null
	 * @throws ApiProblemException Pack 이나 입력 자료가 없거나 적용일이 틀렸을 때
	 * @throws com.altumlab.tabnit.link.IngestFailedException 판을 저장하다가 실패했을 때
	 */
	EditionProcessingResult submit(String packId, String inputSourceId, String fileName, byte[] content,
			LocalDate effectiveDate) {
		return submit(packId, inputSourceId, fileName, content, effectiveDate, com.altumlab.tabnit.link.EditionKind.FULL);
	}

	/**
	 * 위와 같고, 전체 판인지 변경 묶음인지를 받는다 (카드 C-19, D3 6절 "변경 묶음", D2 AD-494). 변경 묶음도 판이다:
	 * 받아들이면 그 판의 변동을 같은 차례로 처리한다 (영향 범위, 규칙, 조치).
	 */
	EditionProcessingResult submit(String packId, String inputSourceId, String fileName, byte[] content,
			LocalDate effectiveDate, com.altumlab.tabnit.link.EditionKind kind) {
		Objects.requireNonNull(kind, "판의 종류는 반드시 있어야 합니다");
		Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
		if (kind == com.altumlab.tabnit.link.EditionKind.PARTIAL && effectiveDate.equals(LocalDate.of(1, 1, 1))) {
			// 변경 묶음의 변동은 적용일의 전날도 본다: 받는 범위의 첫 날에는 처리할 수 없다 (link 도 받지 않는다).
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EDITION", "effectiveDate",
					"변경 묶음의 적용일은 0001-01-02 부터 받습니다. 적용일을 확인해 다시 보내세요.");
		}
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(content, "파일의 내용은 반드시 있어야 합니다");
		Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
		// link 가 받지 않는 값은 여기서 먼저 가린다. 무엇이 틀렸는지를 api 의 문구로 알린다.
		if (effectiveDate.isBefore(LocalDate.of(1, 1, 1)) || effectiveDate.isAfter(LocalDate.of(9999, 12, 31))) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EDITION", "effectiveDate",
					"적용일은 0001-01-01 부터 9999-12-31 까지만 받습니다. 적용일을 확인해 다시 보내세요.");
		}
		if (fileName != null && fileName.indexOf('\u0000') >= 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EDITION", "file",
					"파일의 이름에 쓸 수 없는 글자가 있습니다. 파일의 이름을 고쳐 다시 올리세요.");
		}
		return oneAtATime(packId, () -> {
			PackDefinition pack = pack(packId);
			if (pack.mappings().stream().noneMatch(mapping -> mapping.inputSourceId().equals(inputSourceId))) {
				throw new ApiProblemException(HttpStatus.NOT_FOUND, "INPUT_SOURCE_NOT_FOUND", "inputSourceId",
						"Pack " + packId + " 에 입력 자료 " + inputSourceId + " 가 없습니다. 입력 자료의 식별자를 확인하세요.");
			}
			// 받은 때는 잠금을 잡은 뒤에 읽는다. 받은 차례와 처리하는 차례가 같아진다.
			IngestResult result = this.ingest.ingest(pack, inputSourceId, fileName, content, effectiveDate,
					this.clock.instant(), kind);
			if (result.outcome() != IngestOutcome.ACCEPTED) {
				// 판이 생기지 않았다 (내용이 같거나 거부). 새로 처리할 변동이 없다.
				return new EditionProcessingResult(result, List.of(), false, List.of());
			}
			List<ProcessedChange> done;
			try {
				done = process(pack);
			}
			catch (RuntimeException e) {
				// 판은 이미 받아들여졌다. 투입의 결과를 잃지 않게 돌려주고, 변동의 처리를 하지 못했다고 알린다.
				// 변동은 대기로 남아 있다: 다음에 받아들여진 투입이나 남은 변동의 처리에서 처리된다.
				log.error("판 {} 은 받아들였지만 변동의 처리를 시작하지 못했습니다.", result.editionId(), e);
				return new EditionProcessingResult(result, List.of(), true, pendingEvents(result.editionId()));
			}
			// 그 판의 변동 이벤트는 잠금을 놓기 전에 읽는다. 뒤에 온 요청이 상태를 바꾸기 전의 것이다.
			// 읽지 못해도 처리한 결과는 그대로 돌려준다.
			return new EditionProcessingResult(result, done, false, pendingEvents(result.editionId()));
		});
	}

	/**
	 * 등록 하나의 결과.
	 *
	 * @param registration 읽은 등록
	 * @param effectiveDate 이 등록의 적용일
	 * @param result 그 묶음을 넣고 변동을 처리한 결과
	 */
	record Registration(com.altumlab.tabnit.link.DirectRegistration.Registration registration, LocalDate effectiveDate,
			EditionProcessingResult result) {
	}

	/**
	 * 개체 하나를 등록한다 (카드 C-20, D3 6절 "직접 등록", D2 AD-495). 등록 하나는 그 유형의 직접 등록 입력 자료의
	 * 변경 묶음 하나다: 받아들이면 판 올리기와 같은 차례로 그 변동을 처리한다 (영향 범위, 규칙, 조치).
	 *
	 * <p>등록할 것을 읽고 받을 수 있는지 보는 일은 받은 함수가 link 에 시킨다. 그 Pack 의 판 처리를 하나씩 하게 잡은
	 * 뒤에 부른다: 확인한 것과 넣는 것 사이에 다른 등록이나 판이 끼어들지 않는다.
	 *
	 * @param effectiveDate 적용일을 주는 곳. 차례를 잡은 뒤에 한 번 부른다: 요청이 적용일을 주지 않았을 때의 "오늘"이
	 *        받은 차례와 어긋나지 않는다 (먼저 온 요청이 기다리는 사이 날짜가 넘어가, 뒤에 온 요청보다 앞선 날이 되는 일)
	 * @param prepare Pack 의 정의를 받아 등록을 읽어 돌려준다. 받을 수 없으면 {@link ApiProblemException} 을 던진다
	 * @throws ApiProblemException Pack 이 없을 때, 그리고 prepare 가 던진 것
	 * @throws com.altumlab.tabnit.link.IngestFailedException 판을 저장하다가 실패했을 때
	 */
	Registration register(String packId, Supplier<LocalDate> effectiveDate,
			java.util.function.Function<PackDefinition, com.altumlab.tabnit.link.DirectRegistration.Registration> prepare) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(effectiveDate, "적용일을 주는 곳은 반드시 있어야 합니다");
		Objects.requireNonNull(prepare, "등록을 읽는 함수는 반드시 있어야 합니다");
		return oneAtATime(packId, () -> {
			PackDefinition stored = pack(packId);
			LocalDate date = Objects.requireNonNull(effectiveDate.get(), "적용일은 반드시 있어야 합니다");
			com.altumlab.tabnit.link.DirectRegistration.Registration registration = prepare.apply(stored);
			// 직접 등록의 입력 자료는 Pack 의 매핑에 없다: 그 매핑을 더한 정의를 link 에 넘긴다.
			PackDefinition pack = com.altumlab.tabnit.link.DirectRegistration.withSource(stored,
					registration.entity().entityType());
			// 받은 때는 잠금을 잡은 뒤에 읽는다. 받은 차례와 처리하는 차례가 같아진다.
			IngestResult result = this.ingest.ingest(pack, registration.inputSourceId(), null, registration.content(),
					date, this.clock.instant(), com.altumlab.tabnit.link.EditionKind.PARTIAL);
			if (result.outcome() != IngestOutcome.ACCEPTED) {
				return new Registration(registration, date, new EditionProcessingResult(result, List.of(), false, List.of()));
			}
			List<ProcessedChange> done;
			try {
				done = process(pack);
			}
			catch (RuntimeException e) {
				// 등록은 이미 됐다. 그 결과를 잃지 않게 돌려주고, 변동의 처리를 하지 못했다고 알린다. 변동은 대기로 남아 있다.
				log.error("등록의 판 {} 은 받아들였지만 변동의 처리를 시작하지 못했습니다.", result.editionId(), e);
				return new Registration(registration, date,
						new EditionProcessingResult(result, List.of(), true, pendingEvents(result.editionId())));
			}
			return new Registration(registration, date,
					new EditionProcessingResult(result, done, false, pendingEvents(result.editionId())));
		});
	}

	/**
	 * 한 요청이 함께 등록하는 것 (카드 C-27): 개체 하나와 그 관계들, 또는 관계 하나.
	 *
	 * @param entity 등록할 개체. 관계만 등록하면 null
	 * @param relations 등록할 관계. 준 차례다
	 */
	record Together(com.altumlab.tabnit.link.DirectRegistration.Registration entity,
			List<com.altumlab.tabnit.link.RelationRegistration.Registration> relations) {

		Together {
			relations = List.copyOf(relations);
		}
	}

	/**
	 * 함께 등록한 결과.
	 *
	 * @param results 등록마다의 결과: 개체가 있으면 그것이 먼저이고, 관계가 준 차례로 잇는다. 받지 않았으면 비어 있다
	 * @param notAccepted 하나를 받지 않아 아무것도 넣지 않았으면 그 까닭. 모두 넣었으면 null
	 */
	record TogetherDone(Together registrations, LocalDate effectiveDate, List<EditionProcessingResult> results,
			com.altumlab.tabnit.link.EditionIngest.NotAcceptedException notAccepted) {
	}

	/**
	 * 개체 하나와 그 관계들, 또는 관계 하나를 함께 등록한다 (카드 C-27, D3 6절 "직접 등록", D2 AD-535). 등록마다 변경 묶음
	 * 하나다. 모두 되거나 모두 안 된다. 모두 넣은 뒤에 판 올리기와 같은 차례로 그 변동들을 처리한다.
	 *
	 * @param prepare Pack 의 정의와 적용일을 받아 등록할 것을 읽어 돌려준다. 받을 수 없으면 {@link ApiProblemException} 을 던진다
	 * @throws ApiProblemException Pack 이 없을 때, 그리고 prepare 가 던진 것
	 * @throws com.altumlab.tabnit.link.IngestFailedException 저장하다가 실패했을 때
	 */
	TogetherDone registerTogether(String packId, Supplier<LocalDate> effectiveDate,
			java.util.function.BiFunction<PackDefinition, LocalDate, Together> prepare) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(effectiveDate, "적용일을 주는 곳은 반드시 있어야 합니다");
		Objects.requireNonNull(prepare, "등록을 읽는 함수는 반드시 있어야 합니다");
		return oneAtATime(packId, () -> {
			PackDefinition stored = pack(packId);
			LocalDate date = Objects.requireNonNull(effectiveDate.get(), "적용일은 반드시 있어야 합니다");
			Together together = prepare.apply(stored, date);
			// 직접 등록의 입력 자료는 Pack 의 매핑에 없다: 그 매핑들을 더한 정의를 link 에 넘긴다.
			PackDefinition pack = stored;
			List<com.altumlab.tabnit.link.EditionIngest.Submission> submissions = new java.util.ArrayList<>();
			if (together.entity() != null) {
				pack = com.altumlab.tabnit.link.DirectRegistration.withSource(pack, together.entity().entity().entityType());
			}
			for (com.altumlab.tabnit.link.RelationRegistration.Registration relation : together.relations()) {
				pack = com.altumlab.tabnit.link.RelationRegistration.withSource(pack, relation);
			}
			if (together.entity() != null) {
				submissions.add(new com.altumlab.tabnit.link.EditionIngest.Submission(pack, together.entity().inputSourceId(),
						together.entity().content(), List.of()));
			}
			for (com.altumlab.tabnit.link.RelationRegistration.Registration relation : together.relations()) {
				submissions.add(new com.altumlab.tabnit.link.EditionIngest.Submission(pack, relation.inputSourceId(),
						relation.content(), relation.ended()));
			}
			List<IngestResult> ingested;
			try {
				// 받은 때는 잠금을 잡은 뒤에 읽는다. 받은 차례와 처리하는 차례가 같아진다.
				ingested = this.ingest.ingestTogether(submissions, date, this.clock.instant());
			}
			catch (com.altumlab.tabnit.link.EditionIngest.NotAcceptedException e) {
				return new TogetherDone(together, date, List.of(), e);
			}
			List<ProcessedChange> done = List.of();
			boolean notStarted = false;
			try {
				done = process(pack);
			}
			catch (RuntimeException e) {
				// 등록은 이미 됐다. 그 결과를 잃지 않게 돌려주고, 변동의 처리를 하지 못했다고 알린다. 변동은 대기로 남아 있다.
				log.error("등록의 판 {} 들은 받아들였지만 변동의 처리를 시작하지 못했습니다.",
						ingested.stream().map(IngestResult::editionId).toList(), e);
				notStarted = true;
			}
			List<EditionProcessingResult> results = new java.util.ArrayList<>();
			for (IngestResult result : ingested) {
				results.add(new EditionProcessingResult(result, done, notStarted, pendingEvents(result.editionId())));
			}
			return new TogetherDone(together, date, results, null);
		});
	}

	/**
	 * 격리된 행을 판정한 결과.
	 *
	 * @param decision 판정한 뒤의 그 행과, 승인했으면 넣은 결과
	 * @param result 승인한 행을 넣고 그 변동을 처리한 결과. 반려했으면 null
	 */
	record QuarantineOutcome(com.altumlab.tabnit.link.QuarantineDecision decision, EditionProcessingResult result) {
	}

	/**
	 * 격리된 행을 승인하거나 반려한다 (카드 C-22, D3 6절 "품질 게이트", D2 AD-496). 승인한 행은 변경 묶음 하나로 들어온다:
	 * 받아들이면 판 올리기와 같은 차례로 그 변동을 처리한다. 그 Pack 의 판 처리를 하나씩 하게 잡은 뒤에 한다.
	 *
	 * @throws ApiProblemException Pack 이 없을 때
	 * @throws com.altumlab.tabnit.link.QuarantineDecisionRejectedException 판정을 받지 않을 때
	 * @throws com.altumlab.tabnit.link.IngestFailedException 저장하다가 실패했을 때
	 */
	QuarantineOutcome decideQuarantined(String packId, String quarantinedRowId, boolean approve, String decidedBy,
			String note) {
		return decideQuarantined(packId, quarantinedRowId, approve, decidedBy, note, false);
	}

	/**
	 * 위와 같고, 그 판정을 다음에도 쓰도록 남길 수 있다 (카드 C-29, D2 AD-531).
	 *
	 * @param remember 같은 키의 행이 같은 값으로 다시 왔을 때 사람을 기다리지 않고 이 판정대로 처리하게 남기는가
	 */
	QuarantineOutcome decideQuarantined(String packId, String quarantinedRowId, boolean approve, String decidedBy,
			String note, boolean remember) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(quarantinedRowId, "격리된 행의 식별자는 반드시 있어야 합니다");
		return oneAtATime(packId, () -> {
			PackDefinition pack = pack(packId);
			// 판정한 때는 잠금을 잡은 뒤에 읽는다. 넣는 판의 받은 때가 된다.
			if (!approve) {
				return new QuarantineOutcome(this.ingest.reject(quarantinedRowId, decidedBy, note, this.clock.instant(), remember),
						null);
			}
			com.altumlab.tabnit.link.QuarantineDecision decision = this.ingest.approve(pack, quarantinedRowId, decidedBy,
					note, this.clock.instant(), remember);
			IngestResult result = decision.ingest();
			if (result.outcome() != IngestOutcome.ACCEPTED) {
				return new QuarantineOutcome(decision, new EditionProcessingResult(result, List.of(), false, List.of()));
			}
			List<ProcessedChange> done;
			try {
				done = process(pack);
			}
			catch (RuntimeException e) {
				// 승인한 행은 이미 들어갔다. 그 결과를 잃지 않게 돌려주고, 변동의 처리를 하지 못했다고 알린다.
				log.error("승인한 격리된 행의 판 {} 은 받아들였지만 변동의 처리를 시작하지 못했습니다.", result.editionId(), e);
				return new QuarantineOutcome(decision,
						new EditionProcessingResult(result, List.of(), true, pendingEvents(result.editionId())));
			}
			return new QuarantineOutcome(decision,
					new EditionProcessingResult(result, done, false, pendingEvents(result.editionId())));
		});
	}

	/** 판의 변동 이벤트. 읽지 못하면 까닭을 기록에 남기고 빈 목록을 돌려준다: 판은 이미 받아들여졌다. */
	private List<ChangeEvent> pendingEvents(String editionId) {
		try {
			return this.editions.changeEvents(editionId);
		}
		catch (RuntimeException e) {
			log.error("판 {} 의 변동 이벤트를 읽지 못했습니다.", editionId, e);
			return List.of();
		}
	}

	/**
	 * 그 Pack 의 처리되지 않은 변동 이벤트(대기, 실패)를 정해진 차례로 모두 처리한다. 실패했던 것은 지금의 자료와
	 * 지금의 규칙으로 처음부터 다시 계산한다 (D2 AD-154).
	 *
	 * @return 처리한 변동 이벤트. 처리한 차례다. 없으면 빈 목록
	 * @throws ApiProblemException Pack 이 없을 때
	 */
	List<ProcessedChange> processPending(String packId) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		return oneAtATime(packId, () -> process(pack(packId)));
	}

	/**
	 * 그 Pack 의 처리되지 않은 변동 이벤트(대기, 실패)를 그 판과 실패의 까닭과 함께 읽는다. 처리하는 차례다 (D2 AD-207).
	 * 읽기만 한다: 판 처리를 기다리지 않는다.
	 *
	 * @throws ApiProblemException Pack 이 없을 때
	 */
	List<UnprocessedChange> unprocessed(String packId) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		pack(packId);
		// 변동 이벤트와 까닭은 한 시점의 것으로 함께 읽는다. 그 사이에 다시 처리가 끼어들어도 서로 어긋나지 않는다.
		UnprocessedChangeEvents read = this.changeEvents.unprocessedWithFailureDetails(packId);
		// 판은 식별자로 찾는 데만 쓴다.
		Map<String, Edition> editionsById = new TreeMap<>();
		List<UnprocessedChange> found = new ArrayList<>();
		for (ChangeEvent event : read.events()) {
			Edition edition = editionsById.computeIfAbsent(event.editionId(),
					id -> this.editions.findEdition(id).orElse(null));
			if (edition == null) {
				// 저장소가 어긋났다. 변동 이벤트는 판을 가리키므로 생기지 않아야 한다.
				throw new IllegalStateException("변동 이벤트 " + event.id() + " 의 판 " + event.editionId()
						+ " 이 없습니다. 저장소의 상태를 확인하세요.");
			}
			// 실패가 아닌 것(대기)에는 까닭이 없다.
			found.add(new UnprocessedChange(event, edition,
					event.status() == ChangeEventStatus.FAILED ? read.failuresOf(event.id()) : List.of()));
		}
		return found;
	}

	/** 처리되지 않은 변동 이벤트 하나와 그 판, 실패의 까닭. */
	record UnprocessedChange(ChangeEvent event, Edition edition, List<ChangeFailureDetail> failures) {
	}

	/**
	 * 그 Pack 의 처리 차례에서 일을 한다. 판 처리와 같은 차례를 쓴다: 판을 처리하는 동안에는 기다리고, 이 일을 하는
	 * 동안에는 그 Pack 의 판 처리가 기다린다. Pack 의 재적재가 쓴다 (D2 AD-331).
	 *
	 * @param packId Pack 의 식별자. 아직 적재되지 않은 것이어도 된다
	 */
	<T> T inTurn(String packId, Supplier<T> work) {
		Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
		Objects.requireNonNull(work, "할 일은 반드시 있어야 합니다");
		return oneAtATime(packId, work);
	}

	private PackDefinition pack(String packId) {
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		return (packId.indexOf('\u0000') >= 0 ? Optional.<PackDefinition>empty() : this.packs.find(packId))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + packId + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하거나 먼저 적재하세요."));
	}

	/**
	 * 변동 하나에 지금의 규칙을 돌려 본 것 (카드 B-21, D2 AD-441).
	 *
	 * @param scope 지금 계산한 영향 범위. 영향 범위를 계산하지 못했으면 null
	 * @param simulation 규칙을 돌려 본 결과. 영향 범위를 계산하지 못했거나 규칙을 돌리지 못했으면 null
	 * @param failedStage 처리한다면 실패할 단계 (`IMPACT`, `RULES`). 실패하지 않으면 null
	 * @param failureCode 그 이유의 코드. 처리할 때 변동 이벤트에 남는 것과 같다. 실패하지 않으면 null
	 */
	record Simulated(ChangeEvent event, Edition edition, PackDefinition pack, ImpactScope scope,
			com.altumlab.tabnit.rules.ActionSimulation simulation, String failedStage, String failureCode) {
	}

	/**
	 * 변동 하나에 지금 적재된 규칙을 저장하지 않고 돌려 본다 (카드 B-21, D2 AD-441).
	 *
	 * <p>{@link #processOne} 과 같은 길이다: 그 판의 적용일과 전날로 영향 범위를 지금 계산하고, 같은 값으로 규칙을
	 * 평가해 조치를 만든다. 다른 것은 저장하지 않는다는 것뿐이다: 영향 범위, 조치, 변동 이벤트의 상태가 바뀌지 않는다.
	 * 그 Pack 의 다른 처리를 기다리지 않는다 (읽기만 한다).
	 *
	 * @throws ApiProblemException 그런 변동 이벤트가 없거나 그 Pack 이 적재되어 있지 않을 때
	 */
	Simulated simulate(String changeEventId) {
		return simulate(changeEventId, false);
	}

	/**
	 * {@link #simulate(String)} 과 같다. 다만 꺼 둔 규칙을 모두 켠 것으로 돌릴 수 있다 (카드 B-22, D2 AD-443).
	 *
	 * @param includeDisabled 참이면 꺼 둔 규칙을 켠 것으로 평가한다. Pack 을 고쳐 그 규칙들을 켠 뒤 처리한 결과와 같다
	 */
	Simulated simulate(String changeEventId, boolean includeDisabled) {
		ChangeEvent event = this.changeEvents.find(changeEventId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "CHANGE_EVENT_NOT_FOUND", "changeEventId",
					"그런 변동 이벤트가 없습니다. 변동 이벤트의 식별자를 확인하세요."));
		Edition edition = this.editions.findEdition(event.editionId())
			.orElseThrow(() -> new IllegalStateException(
					"변동 이벤트 " + event.id() + " 의 판 " + event.editionId() + " 이 없습니다. 저장소의 상태를 확인하세요."));
		return simulate(event, edition, pack(edition.packId()), includeDisabled);
	}

	/**
	 * 변동 하나에 넘겨받은 정의의 규칙을 저장하지 않고 돌려 본다 (카드 B-38, D2 AD-566): 규칙의 작업 사본으로 배포하기 전에
	 * 저장된 변동을 다시 평가하는 데 쓴다. 그 정의는 적재된 것이 아니어도 된다. {@link #simulate(String, boolean)} 과 같은 길이다.
	 *
	 * @param pack 평가할 정의. 그 변동의 Pack 의 것이어야 한다
	 */
	Simulated simulateWith(String changeEventId, PackDefinition pack) {
		ChangeEvent event = this.changeEvents.find(changeEventId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "CHANGE_EVENT_NOT_FOUND", "changeEventId",
					"그런 변동 이벤트가 없습니다. 변동 이벤트의 식별자를 확인하세요."));
		Edition edition = this.editions.findEdition(event.editionId())
			.orElseThrow(() -> new IllegalStateException(
					"변동 이벤트 " + event.id() + " 의 판 " + event.editionId() + " 이 없습니다. 저장소의 상태를 확인하세요."));
		if (!edition.packId().equals(pack.packId())) {
			throw new IllegalArgumentException("변동 이벤트 " + event.id() + " 는 Pack " + pack.packId() + " 의 것이 아닙니다.");
		}
		return simulate(event, edition, pack, false);
	}

	private Simulated simulate(ChangeEvent event, Edition edition, PackDefinition pack, boolean includeDisabled) {
		ImpactScope scope;
		try {
			scope = scope(pack, directions(pack), event, edition.effectiveDate());
		}
		catch (UnknownImpactDirectionException e) {
			return new Simulated(event, edition, pack, null, null, ChangeFailedStage.IMPACT.name(), "UNKNOWN_IMPACT_DIRECTION");
		}
		catch (CoreStorageException e) {
			// 저장소에서 읽지 못했다. 돌려 본 답이 아니다: 그대로 알린다.
			throw e;
		}
		catch (RuntimeException e) {
			log.warn("변동 이벤트 {} 에 규칙을 돌려 보다가 영향 범위를 계산하지 못했습니다.", event.id(), e);
			return new Simulated(event, edition, pack, null, null, ChangeFailedStage.IMPACT.name(), "IMPACT_REJECTED");
		}
		com.altumlab.tabnit.rules.ActionSimulation simulation;
		try {
			simulation = this.actions.simulate(pack, ruleChange(event, edition, pack),
					new BasisEdition(edition.inputSourceId(), edition.editionNo()), scope, pack.defaultMaxDepth(),
					this.clock.instant(), includeDisabled);
		}
		catch (ActionStorageException e) {
			throw e;
		}
		catch (RuntimeException e) {
			log.warn("변동 이벤트 {} 에 규칙을 돌려 보지 못했습니다.", event.id(), e);
			return new Simulated(event, edition, pack, scope, null, ChangeFailedStage.RULES.name(), "RULES_REJECTED");
		}
		boolean failed = !simulation.failures().isEmpty();
		return new Simulated(event, edition, pack, scope, simulation, failed ? ChangeFailedStage.RULES.name() : null,
				failed ? "RULE_FAILED" : null);
	}

	/** 영향 방향은 Pack 에서 읽어 core 에 넘긴다 (D2 AD-66). 이름으로 찾는 데만 쓴다. */
	private static Map<String, ImpactDirection> directions(PackDefinition pack) {
		Map<String, ImpactDirection> directions = new TreeMap<>();
		for (RelationTypeDefinition type : pack.relationTypes()) {
			directions.put(type.name(), ImpactDirection.valueOf(type.impactDirection().name()));
		}
		return directions;
	}

	/** 변동 하나의 영향 범위. 적용일 전날과 적용일 두 날짜로 본다 (D2 AD-100). 처리할 때와 돌려 볼 때가 함께 쓴다. */
	private ImpactScope scope(PackDefinition pack, Map<String, ImpactDirection> directions, ChangeEvent event,
			LocalDate effective) {
		return this.impact.impactScope(new ImpactRequest(event.targetEntityIds(), List.of(effective.minusDays(1), effective),
				directions, pack.defaultMaxDepth()));
	}

	/**
	 * 규칙에 넘기는 변동. 규칙이 입력 자료와 그 행에서 바뀐 것을 가릴 수 있게 함께 넘긴다 (D2 AD-290, AD-291).
	 * 바뀐 것을 남기기 전에 만들어진 변동 이벤트는 그것을 모른다 (null): 그것을 가리는 규칙은 실패로 알려진다.
	 */
	private RuleChange ruleChange(ChangeEvent event, Edition edition, PackDefinition evaluated) {
		// 되풀이된 변동에만 걸리는 규칙이 세는 것 (D2 AD-570, AD-574): 그 주 개체에 그 판의 적용일까지 변동이 있었던 판들의 적용일 (판마다 하나).
		// 철회된 변동은 빠진다 (평가하는 이 변동은 철회됐어도 넣는다: 이번 것을 넣어 센다). 세는 것은 rules 가 한다.
		// 평가할 정의에 되풀이를 적은 규칙 (꺼 둔 것도)이 있을 때만 읽는다: 없으면 지난 변동을 쓰는 규칙이 없어 모르는 것
		// (null)으로 넘겨도 된다. 그런 규칙이 없는 Pack 의 변동마다 질의가 하나씩 더 들지 않는다.
		List<LocalDate> recent = null;
		if (evaluated.rules().stream().anyMatch(com.altumlab.tabnit.pack.RuleDefinition::limitsRepeats)) {
			try {
				recent = this.changeEvents.changeDatesOf(edition.packId(), event.primaryEntityId(), edition.effectiveDate(),
						event.id());
			}
			catch (org.springframework.dao.DataAccessException e) {
				// 저장소에서 읽지 못했다: 규칙이 거부한 것과 가려 알린다 (부르는 쪽이 저장소의 실패로 다룬다).
				throw new ActionStorageException("변동 이벤트 " + event.id() + " 의 주 개체에 일어난 지난 변동을 읽지 못했습니다."
						+ " 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
			}
		}
		return new RuleChange(event.id(), RuleChangeKind.valueOf(event.kind().name()), event.primaryEntityId(),
				event.targetEntityIds(), edition.effectiveDate(), edition.inputSourceId(), event.changedAttributes(),
				event.changedRelationTypes(), recent);
	}

	/** 변동 하나가 실패해도 나머지는 계속 처리한다 (D2 AD-236). */
	private List<ProcessedChange> process(PackDefinition pack) {
		Map<String, ImpactDirection> directions = directions(pack);
		List<ProcessedChange> done = new ArrayList<>();
		List<ChangeEvent> events = this.changeEvents.unprocessed(pack.packId());
		// 섀도로 걸린 작업 사본의 규칙. 처리할 변동이 있을 때 한 번만 읽는다. 읽지 못해도 처리는 그대로 한다.
		ShadowContext shadow = events.isEmpty() ? ShadowContext.NONE : shadowOf(pack.packId());
		for (ChangeEvent event : events) {
			try {
				done.add(processOne(pack, directions, event, shadow));
			}
			catch (RuntimeException e) {
				// 처리됨이나 실패의 표시 자체를 하지 못했다 (저장소 오류 등). 그 변동의 상태는 바뀌지 않았다: 다음 처리에서
				// 다시 시도된다. 조치가 이미 저장되어 있었다면 그때 표시만 된다 (D2 AD-228). 나머지는 계속 처리한다.
				log.error("변동 이벤트 {} 의 처리 결과를 표시하지 못했습니다.", event.id(), e);
				done.add(new ProcessedChange(event.id(), event.editionId(), event.itemKey(), false, null, NOT_RECORDED, 0));
			}
		}
		return done;
	}

	private ProcessedChange processOne(PackDefinition pack, Map<String, ImpactDirection> directions, ChangeEvent event,
			ShadowContext shadow) {
		Edition edition = this.editions.findEdition(event.editionId()).orElse(null);
		if (edition == null) {
			// 저장소가 어긋났다. 변동 이벤트는 판을 가리키므로 생기지 않아야 한다. 이 변동만 실패로 표시한다.
			return failed(event, ChangeFailedStage.IMPACT, "EDITION_NOT_FOUND", new IllegalStateException(
					"변동 이벤트 " + event.id() + " 의 판 " + event.editionId() + " 이 없습니다. 저장소의 상태를 확인하세요."));
		}
		LocalDate effective = edition.effectiveDate();
		ImpactScope scope;
		try {
			// 적용일 전날과 적용일 두 날짜로 본다 (D2 AD-100). 합치는 일은 core 가 한다.
			scope = scope(pack, directions, event, effective);
		}
		catch (UnknownImpactDirectionException e) {
			return failed(event, ChangeFailedStage.IMPACT, "UNKNOWN_IMPACT_DIRECTION", e);
		}
		catch (CoreStorageException e) {
			return failed(event, ChangeFailedStage.IMPACT, "STORAGE_FAILURE", e);
		}
		catch (RuntimeException e) {
			// 그 밖의 모든 오류. 프로그램의 잘못일 수도 있다. 까닭은 기록에 남고, 변동은 실패로 남아 다시 시도된다.
			return failed(event, ChangeFailedStage.IMPACT, "IMPACT_REJECTED", e);
		}
		ActionGeneration generation;
		try {
			// 저장하는 때는 변동마다 여기서 읽어 엔진에 값으로 넘긴다. 엔진은 시계를 읽지 않는다.
			Instant now = this.clock.instant();
			generation = this.actions.generate(pack, ruleChange(event, edition, pack),
					new BasisEdition(edition.inputSourceId(), edition.editionNo()), scope, pack.defaultMaxDepth(), now);
		}
		catch (ActionStorageException e) {
			return failed(event, ChangeFailedStage.RULES, "STORAGE_FAILURE", e);
		}
		catch (RuntimeException e) {
			return failed(event, ChangeFailedStage.RULES, "RULES_REJECTED", e);
		}
		if (generation.outcome() == ActionGeneration.Outcome.RULE_FAILED) {
			// 평가에 실패한 규칙이 있다. 아무것도 저장되지 않았다 (D2 AD-227).
			log.warn("변동 이벤트 {} 의 규칙 실행이 실패했습니다. 실패한 규칙: {}", event.id(), generation.failures());
			// 어느 규칙이 왜 실패했는지를 변동 이벤트에 함께 남긴다 (D2 AD-321, AD-345). 규칙 번호 순 그대로다.
			List<ChangeFailureDetail> details = generation.failures()
				.stream()
				.map(failure -> new ChangeFailureDetail(failure.ruleNo(), failure.code(), failure.entityId(),
						failure.attributeName(), failure.value()))
				.toList();
			this.changeEvents.markFailed(event.id(), ChangeFailedStage.RULES, "RULE_FAILED", details);
			return new ProcessedChange(event.id(), event.editionId(), event.itemKey(), false, ChangeFailedStage.RULES.name(),
					"RULE_FAILED", 0, details);
		}
		// 저장했거나 이미 저장되어 있었다. 저장한 뒤 표시하기 전에 멈췄던 변동은 여기서 표시만 된다 (D2 AD-228).
		this.changeEvents.markProcessed(event.id());
		shadowEvaluate(shadow, event, edition, scope, generation.actions());
		return new ProcessedChange(event.id(), event.editionId(), event.itemKey(), true, null, null,
				generation.actions().size());
	}

	/**
	 * 이번 처리에서 쓸 섀도.
	 *
	 * @param drafted 섀도로 걸린 작업 사본의 규칙. 섀도가 없거나 (낡은 섀도 포함) 읽지 못했으면 null
	 * @param unreadableHash 섀도가 걸려 있는데 그 규칙으로 평가하지 않을 때 (읽지 못했다, 낡았다)의 그 작업 사본의 지문. 아니면 null
	 * @param failureCode 평가하지 않는 까닭: SHADOW_UNREADABLE (읽지 못했다), SHADOW_STALE (작업 사본을 만든 뒤에 Pack 이 다시
	 *        적재됐다. D2 AD-571). 평가하면 null
	 */
	private record ShadowContext(com.altumlab.tabnit.pack.RuleDrafts.Shadow drafted, String unreadableHash, String failureCode) {

		static final ShadowContext NONE = new ShadowContext(null, null, null);
	}

	/** 섀도로 걸린 작업 사본의 규칙을 읽는다. 읽지 못해도 변동의 처리는 그대로 한다: 변동마다 실패의 줄을 적는다. */
	private ShadowContext shadowOf(String packId) {
		try {
			Optional<com.altumlab.tabnit.pack.RuleDrafts.Shadow> drafted = this.ruleDrafts.shadow(packId, this.clock.instant());
			if (drafted.isPresent()) {
				return new ShadowContext(drafted.get(), null, null);
			}
			// 섀도가 걸려 있는데 낡았다 (Pack 이 다시 적재됐다): 평가하지 않고, 변동마다 그 까닭을 적는다.
			return this.ruleDrafts.shadowStale(packId)
					? this.ruleDrafts.shadowHash(packId).map(hash -> new ShadowContext(null, hash, "SHADOW_STALE"))
						.orElse(ShadowContext.NONE)
					: ShadowContext.NONE;
		}
		catch (RuntimeException e) {
			log.warn("Pack {} 의 섀도로 걸린 작업 사본을 읽지 못했습니다. 섀도 평가 없이 변동을 처리하고 실패로 적습니다.", packId, e);
			try {
				return this.ruleDrafts.shadowHash(packId).map(hash -> new ShadowContext(null, hash, "SHADOW_UNREADABLE"))
					.orElse(ShadowContext.NONE);
			}
			catch (RuntimeException again) {
				log.error("Pack {} 의 섀도로 걸린 작업 사본의 지문도 읽지 못했습니다. 섀도 평가의 실패를 적지 못합니다.", packId, again);
				return ShadowContext.NONE;
			}
		}
	}

	/**
	 * 처리를 마친 변동 하나를 섀도의 규칙으로도 돌려 보고, 실제로 만든 조치와 견준 것을 적는다 (D8 10절 "섀도 평가",
	 * D2 AD-569). <b>조치도 알림도 만들지 않는다.</b> 영향 범위는 처리할 때 계산한 것 그대로다: 달라지는 것은 규칙뿐이다.
	 * 여기서 나는 오류는 변동의 처리에 닿지 않는다: 실패로 적거나, 적지도 못하면 기록 (로그)에 남긴다.
	 */
	private void shadowEvaluate(ShadowContext shadow, ChangeEvent event, Edition edition, ImpactScope scope,
			List<com.altumlab.tabnit.rules.Action> actual) {
		if (shadow.drafted() == null && shadow.unreadableHash() == null) {
			return;
		}
		try {
			Instant now = this.clock.instant();
			String packId = edition.packId();
			if (shadow.drafted() == null) {
				// 섀도의 규칙으로 평가하지 않는다 (읽지 못했다, 낡았다): 그 까닭을 변동마다 남긴다 (빈 자리가 말없이 비지 않는다).
				this.shadows.recordFailure(packId, event.id(), shadow.unreadableHash(), shadow.failureCode(), actual.size(), now);
				return;
			}
			com.altumlab.tabnit.pack.RuleDrafts.Shadow drafted = shadow.drafted();
			com.altumlab.tabnit.rules.ActionSimulation simulation;
			try {
				simulation = this.actions.simulate(drafted.definition(), ruleChange(event, edition, drafted.definition()),
						new BasisEdition(edition.inputSourceId(), edition.editionNo()), scope,
						drafted.definition().defaultMaxDepth(), now);
			}
			catch (ActionStorageException e) {
				// 저장소에서 읽지 못했다: 규칙이 거부한 것과 가려 적는다 (변동의 처리와 같은 이름이다).
				log.warn("변동 이벤트 {} 의 섀도 평가를 저장소 때문에 하지 못했습니다.", event.id(), e);
				this.shadows.recordFailure(packId, event.id(), drafted.contentHash(), "STORAGE_FAILURE", actual.size(), now);
				return;
			}
			catch (RuntimeException e) {
				log.warn("변동 이벤트 {} 의 섀도 평가를 하지 못했습니다. 변동의 처리와 조치는 그대로입니다.", event.id(), e);
				this.shadows.recordFailure(packId, event.id(), drafted.contentHash(), "RULES_REJECTED", actual.size(), now);
				return;
			}
			this.shadows.record(packId, event.id(), drafted.contentHash(), actual, simulation, now);
		}
		catch (RuntimeException e) {
			// 평가는 했는데 적지 못했거나, 실패를 적지 못했다. 틀린 까닭을 적지 않고 기록 (로그)에만 남긴다.
			log.error("변동 이벤트 {} 의 섀도 평가를 적지 못했습니다. 변동의 처리와 조치는 그대로입니다.", event.id(), e);
		}
	}

	/** 실패로 표시한다. 까닭은 기록(로그)에 남기고, 변동 이벤트에는 단계와 이유의 코드를 적는다. */
	private ProcessedChange failed(ChangeEvent event, ChangeFailedStage stage, String code, RuntimeException cause) {
		log.warn("변동 이벤트 {} 의 처리가 {} 단계에서 실패했습니다 ({}).", event.id(), stage, code, cause);
		this.changeEvents.markFailed(event.id(), stage, code);
		return new ProcessedChange(event.id(), event.editionId(), event.itemKey(), false, stage.name(), code, 0);
	}

	/**
	 * Pack 하나에 한 번에 하나만 한다 (D2 AD-235).
	 *
	 * <p>먼저 이 프로세스 안의 잠금에서 기다린다. 기다리는 동안에는 연결을 쥐지 않는다: 같은 Pack 에 호출이 몰려도
	 * 기다리는 쪽이 연결 풀을 비우지 않는다. 그다음 데이터베이스의 권고 잠금을 잡는다: 앱이 여럿 떠 있어도 성립한다.
	 * 권고 잠금은 트랜잭션의 것으로 잡는다. 그 연결의 트랜잭션이 끝나면 (되돌리거나, 연결이 끊기거나, 풀로 돌아가면서)
	 * 반드시 풀린다. 풀리지 않은 잠금이 연결에 남아 풀로 돌아가는 일이 없다.
	 */
	private <T> T oneAtATime(String packId, Supplier<T> work) {
		ReentrantLock local = this.localLocks[Math.floorMod(packId.hashCode(), this.localLocks.length)];
		String running = this.current.get();
		if (running != null) {
			// 처리하는 도중에 처리를 다시 부르면 (같은 Pack 이면) 자기 자신을 끝없이 기다리거나, (다른 Pack 이면) 잠금을
			// 잡는 차례가 엇갈려 서로 기다릴 수 있다. 겹쳐 부르지 않는다.
			throw new IllegalStateException("Pack " + running + " 을 처리하는 도중에 Pack " + packId
					+ " 의 처리를 다시 불렀습니다. 처리는 겹쳐 부를 수 없습니다. 부르는 코드를 확인하세요.");
		}
		local.lock();
		this.current.set(packId);
		try {
			Connection connection;
			try {
				connection = this.dataSource.getConnection();
			}
			catch (SQLException e) {
				throw lockFailed(packId, e);
			}
			RuntimeException failure = null;
			try {
				try {
					connection.setAutoCommit(false);
					try (PreparedStatement statement = connection
						.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
						statement.setString(1, LOCK_PREFIX + packId);
						statement.execute();
					}
				}
				catch (SQLException e) {
					throw lockFailed(packId, e);
				}
				return work.get();
			}
			catch (RuntimeException e) {
				failure = e;
				throw e;
			}
			finally {
				try {
					// 트랜잭션을 끝내 잠금을 푼다. 이 연결로는 잠금 말고 아무것도 하지 않았다.
					connection.rollback();
					connection.setAutoCommit(true);
				}
				catch (SQLException e) {
					// 끝내지 못한 연결은 깨진 것이다. 닫으면 풀이 버리고, 세션이 끝나면서 잠금도 풀린다. 일의 결과는 그대로 돌려준다.
					log.warn("Pack {} 의 처리 차례를 놓는 데 실패했습니다. 연결이 끊긴 것으로 보입니다.", packId, e);
					if (failure != null) {
						failure.addSuppressed(e);
					}
				}
				try {
					connection.close();
				}
				catch (SQLException e) {
					log.warn("Pack {} 의 처리 차례를 잡았던 연결을 닫지 못했습니다.", packId, e);
				}
			}
		}
		finally {
			this.current.remove();
			local.unlock();
		}
	}

	private static IllegalStateException lockFailed(String packId, SQLException cause) {
		return new IllegalStateException("Pack " + packId + " 의 처리 차례를 잡지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", cause);
	}
}
