package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.pack.PackChangeRejectedException;
import com.altumlab.tabnit.pack.PackInvalidException;
import com.altumlab.tabnit.pack.PackLoadResult;
import com.altumlab.tabnit.pack.PackLoader;
import com.altumlab.tabnit.pack.PackProblem;
import com.altumlab.tabnit.pack.PackSignaturePolicy;
import com.altumlab.tabnit.pack.PackSignatureRejectedException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;

/**
 * 서버의 Pack 폴더에 있는 Pack 하나를 적재한다 (D2 AD-272, D7 10절).
 *
 * <p>Pack 은 올리지 않는다. 설치할 때 정한 폴더 바로 아래의 폴더를 이름으로 고른다. 읽고 검증하고 저장하는 것은 pack 이
 * 한다. 여기서는 이름이 그 폴더 밖을 가리키지 못하게 하고, pack 의 거부를 응답에 담을 모양으로 바꾼다.
 */
class PackLoading {

	/** 폴더의 이름으로 받는 글자. 경로를 가르는 글자와 점이 들어올 수 없다. Pack 의 식별자의 규칙은 pack 이 본다. */
	private static final Pattern SAFE_NAME = Pattern.compile("[a-z0-9-]{1,100}");

	/** 가린 자리에 적는 글자. Pack 의 폴더는 그 안의 이름이 이어지도록 빈 글자로, 그 위의 폴더는 표시로 바꾼다. */
	private static final String HIDDEN_FOLDER = "";

	private static final String HIDDEN_ROOT = "(Pack 폴더)";

	private final PackLoader loader;

	/** 판의 기록. 판이 들어온 입력 자료를 묻는 데 쓴다 (D2 AD-159). */
	private final EditionRecords editions;

	private final Clock clock;

	/** 설치 설정 tabnit.packs-dir. 정하지 않았으면 빈 글자다. */
	private final String packsDirectory;

	/** 적재는 한 번에 하나씩 한다. */
	private final ReentrantLock oneAtATime = new ReentrantLock();

	/** 판 처리. 같은 Pack 의 판 처리와 재적재가 한 번에 하나만 되게 그 차례를 함께 쓴다 (D2 AD-331). */
	private final EditionProcessing processing;

	/** 승인을 요구하는 설치인가. 설치 설정 tabnit.pack-load.approval-required (D7 10절 "적재의 승인", D2 AD-498). */
	private final boolean approvalRequired;

	private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PackLoading.class);

	/** 문서 통합의 선언을 읽는 것 (D6 9-1절, 카드 M-05). 문서 통합이 꺼져 있으면 아무 일도 하지 않는다. 붙이지 않았으면 null. */
	private DocumentBindings documentBindings;

	/** 적재한 정의를 읽는다: 선언을 정의와 맞춰 보는 데 쓴다. */
	private final com.altumlab.tabnit.pack.PackDefinitions definitions;

	/** 적재한 뒤에 문서 통합의 선언을 읽게 한다. */
	PackLoading withDocumentBindings(DocumentBindings bindings) {
		this.documentBindings = bindings;
		return this;
	}

	/**
	 * 적재가 된 뒤에 그 폴더의 문서 통합의 선언 (documents.ttl)을 읽힌다. 엔진은 그 파일을 모른다 (D2 AD-599): 선언이 틀려도
	 * 적재는 그대로 되고, 틀린 곳은 적재의 알림에 더해 돌려준다.
	 */
	private PackLoadResult withDeclaration(Path folder, PackLoadResult result) {
		if (this.documentBindings == null || !this.documentBindings.enabled()) {
			return result;
		}
		List<com.altumlab.tabnit.pack.PackWarning> more;
		try {
			more = this.documentBindings.refresh(this.definitions.find(result.packId()).orElseThrow(), folder, this.clock.instant());
		}
		catch (RuntimeException e) {
			// Pack 은 이미 적재됐다: 선언을 읽다 난 오류로 적재의 답을 잃지 않는다. 오류는 기록에 남기고 알림으로 준다.
			LOG.error("문서 통합의 선언을 읽지 못했습니다: Pack {}", result.packId(), e);
			more = this.documentBindings.failed(result.packId());
		}
		if (more.isEmpty()) {
			return result;
		}
		List<com.altumlab.tabnit.pack.PackWarning> warnings = new ArrayList<>(result.warnings());
		warnings.addAll(more);
		return new PackLoadResult(result.packId(), result.outcome(), warnings, result.signatureVerified());
	}

	PackLoading(DataSource dataSource, Clock clock, String packsDirectory, EditionProcessing processing) {
		this(dataSource, clock, packsDirectory, processing, PackSignaturePolicy.none());
	}

	/**
	 * @param signaturePolicy Pack 의 서명을 어떻게 볼지. 설치 설정에서 읽은 것이다 (D7 10절 "Pack 의 서명", D2 AD-490)
	 */
	PackLoading(DataSource dataSource, Clock clock, String packsDirectory, EditionProcessing processing,
			PackSignaturePolicy signaturePolicy) {
		this(dataSource, clock, packsDirectory, processing, signaturePolicy, false);
	}

	/**
	 * @param approvalRequired 승인을 요구하는 설치인가. 참이면 한 번에 적재하는 길 ({@link #load})을 닫는다
	 */
	PackLoading(DataSource dataSource, Clock clock, String packsDirectory, EditionProcessing processing,
			PackSignaturePolicy signaturePolicy, boolean approvalRequired) {
		this.approvalRequired = approvalRequired;
		this.loader = new PackLoader(dataSource, signaturePolicy);
		this.definitions = new com.altumlab.tabnit.pack.PackDefinitions(dataSource);
		this.editions = new EditionRecords(dataSource);
		this.clock = clock;
		this.packsDirectory = packsDirectory == null ? "" : packsDirectory;
		this.processing = java.util.Objects.requireNonNull(processing, "판 처리는 반드시 있어야 합니다");
	}

	/** 폴더의 이름으로 받을 수 있는 글자인가. */
	static boolean isAcceptableName(String packId) {
		return packId != null && SAFE_NAME.matcher(packId).matches();
	}

	/**
	 * @param packId Pack 폴더 바로 아래에 있는 폴더의 이름
	 * @throws ApiProblemException 이름이 틀렸거나 그 폴더가 없을 때
	 * @throws PackLoadRejectedException pack 이 적재를 거부했을 때
	 */
	PackLoadResult load(String packId) {
		return load(packId, null);
	}

	/**
	 * 위와 같고, 누가 적재했는지를 적재 이력에 남긴다 (D2 AD-458).
	 *
	 * @param loadedBy 적재한 사람의 아이디. 모르면 null
	 */
	PackLoadResult load(String packId, String loadedBy) {
		if (this.approvalRequired) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "PACK_LOAD_APPROVAL_REQUIRED", null,
					"이 설치는 Pack 을 적재할 때 승인을 요구합니다. 적재를 요청하고 (pack-load-requests), Pack 관리 권한이 있는 다른"
							+ " 사람이 승인하면 적재됩니다.");
		}
		// 가릴 속성의 표시를 끄는 적재는 가린 값 보기 권한이 있어야 한다 (D2 AD-586).
		requireUnmaskingAllowed(check(packId));
		// 적재한 때는 차례를 잡은 뒤에 읽는다.
		// 판이 들어온 입력 자료의 매핑만 막는다. 그 Pack 의 판 처리가 끝난 뒤에 묻는다 (D2 AD-142, AD-159).
		return inTurn(packId, folder -> withDeclaration(folder, this.loader.load(folder, this.clock.instant(),
				this.editions.inputSourcesWithEditions(packId), loadedBy)));
	}

	/**
	 * 가릴 속성의 표시를 끄는 변경 (값이 드러난다)은 가린 값 보기 권한이 있는 요청만 한다 (D2 AD-586, 카드 B-49): 적재,
	 * 되돌리기, 그 요청과 승인이 모두 이 문을 지난다. 규칙 워크벤치의 배포와 같은 뜻이다.
	 *
	 * @throws ApiProblemException 표시가 꺼지는 속성이 있는데 그 권한이 없을 때 (403 SENSITIVE_READ_REQUIRED)
	 */
	static void requireUnmaskingAllowed(com.altumlab.tabnit.pack.PackLoadCheck check) {
		if (!check.unmaskedAttributes().isEmpty() && !Masking.sees()) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "SENSITIVE_READ_REQUIRED", "packId",
					"이 변경은 가릴 속성의 표시를 끕니다 (" + String.join(", ", check.unmaskedAttributes())
							+ "): 그 값이 가린 값 보기 권한이 없는 요청에도 보이게 됩니다. 가린 값 보기 권한이 있는 사람이 하세요.");
		}
	}

	/** 승인을 요구하는 설치인가. */
	boolean approvalRequired() {
		return this.approvalRequired;
	}

	/**
	 * 그 Pack 을 적재하면 어떻게 될지를 본다. 저장하지 않는다. 적재의 요청에 쓴다 (D7 10절 "적재의 승인").
	 *
	 * @throws ApiProblemException 이름이 틀렸거나 그 폴더가 없을 때
	 * @throws PackLoadRejectedException pack 이 그 Pack 을 받지 않을 때
	 */
	com.altumlab.tabnit.pack.PackLoadCheck check(String packId) {
		return inTurn(packId,
				folder -> this.loader.check(folder, this.clock.instant(), this.editions.inputSourcesWithEditions(packId)));
	}

	/**
	 * 승인한 요청의 Pack 을 적재한다. 요청을 승인으로 바꾸는 것과 적재는 pack 이 한 번에 한다.
	 *
	 * @param approvedBy 승인한 사람의 아이디
	 * @throws com.altumlab.tabnit.pack.PackLoadRequestRejectedException 그 요청을 승인할 수 없을 때
	 */
	PackLoadResult loadApproved(String packId, int requestSeq, String approvedBy) {
		return inTurn(packId, folder -> withDeclaration(folder, this.loader.loadApproved(folder, this.clock.instant(),
				this.editions.inputSourcesWithEditions(packId), requestSeq, approvedBy)));
	}

	// ── 앞의 버전으로 되돌리기 (카드 B-36, D7 "앞의 버전으로 되돌리기", D2 AD-540) ─────────────────

	/**
	 * 적재 이력의 앞의 적재로 되돌린다. 보관한 정의로 한다: 서버의 Pack 폴더를 보지 않는다.
	 *
	 * @param seq 되돌릴 적재의 차례
	 * @param rolledBackBy 되돌린 사람의 아이디. 모르면 null
	 * @throws ApiProblemException 이름이 틀렸거나, 승인을 요구하는 설치일 때
	 * @throws PackLoadRejectedException pack 이 그 되돌리기를 받지 않을 때
	 */
	PackLoadResult rollback(String packId, int seq, String rolledBackBy) {
		if (this.approvalRequired) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "PACK_LOAD_APPROVAL_REQUIRED", null,
					"이 설치는 Pack 의 정의를 바꿀 때 승인을 요구합니다. 되돌리기를 요청하고 (pack-load-requests 에 rollbackToSeq),"
							+ " Pack 관리 권한이 있는 다른 사람이 승인하면 되돌려집니다.");
		}
		requireUnmaskingAllowed(checkRollback(packId, seq));
		return storedInTurn(packId, () -> this.loader.rollback(packId, seq, this.clock.instant(),
				this.editions.inputSourcesWithEditions(packId), rolledBackBy));
	}

	/** 그 적재로 되돌리면 어떻게 될지를 본다. 저장하지 않는다. 되돌리기의 요청에 쓴다. */
	com.altumlab.tabnit.pack.PackLoadCheck checkRollback(String packId, int seq) {
		return storedInTurn(packId, () -> this.loader.checkRollback(packId, seq, this.clock.instant(),
				this.editions.inputSourcesWithEditions(packId)));
	}

	/** 승인한 되돌리기의 요청대로 되돌린다. 요청을 승인으로 바꾸는 것과 되돌리기는 pack 이 한 번에 한다. */
	PackLoadResult rollbackApproved(String packId, int requestSeq, String approvedBy) {
		return storedInTurn(packId, () -> this.loader.rollbackApproved(packId, this.clock.instant(),
				this.editions.inputSourcesWithEditions(packId), requestSeq, approvedBy));
	}

	/**
	 * 규칙의 작업 사본을 배포하는 일 (카드 B-38, D2 AD-566)을 적재와 같은 차례로 한다: 그 Pack 의 판 처리가 끝난 뒤에, 적재를
	 * 하나씩. 서버의 Pack 폴더를 찾지 않는다.
	 */
	<T> T storedTurn(String packId, java.util.function.Supplier<T> work) {
		return storedInTurn(packId, work);
	}

	/** 판이 들어온 입력 자료. 적재가 받지 않는 변경 (그 매핑을 바꾸는 것)을 가리는 데 쓴다 (D2 AD-159). */
	java.util.Collection<String> inputSourcesWithEditions(String packId) {
		return this.editions.inputSourcesWithEditions(packId);
	}

	/** 이름을 보고, 그 Pack 의 차례를 잡아 일을 한다. 서버의 Pack 폴더를 찾지 않는다: 보관한 것으로 하는 일이다. */
	private <T> T storedInTurn(String packId, java.util.function.Supplier<T> work) {
		if (!isAcceptableName(packId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_PACK_ID", "packId",
					"Pack 의 이름에 쓸 수 없는 글자가 있거나 너무 깁니다. 영어 소문자, 숫자, 붙임표(-)만 써서 100자 이하로 적어 다시 보내세요.");
		}
		try {
			// 적재와 같은 차례로 잡는다: 그 Pack 의 판 처리가 끝난 뒤에, 적재를 하나씩.
			return this.processing.inTurn(packId, () -> {
				this.oneAtATime.lock();
				try {
					return work.get();
				}
				finally {
					this.oneAtATime.unlock();
				}
			});
		}
		catch (PackInvalidException e) {
			// 보관한 정의를 지금의 제품이 읽지 못한다. 문구의 임시 폴더의 경로는 pack 이 가렸다.
			throw PackLoadRejectedException.invalid(e.problems());
		}
		catch (PackChangeRejectedException e) {
			throw PackLoadRejectedException.changeRejected(e.reasons());
		}
	}

	/** 이름을 보고, 폴더를 찾고, 그 Pack 의 차례를 잡아 일을 한다. pack 의 거부를 응답에 담을 모양으로 바꾼다. */
	private <T> T inTurn(String packId, java.util.function.Function<Path, T> work) {
		if (!isAcceptableName(packId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_PACK_ID", "packId",
					"Pack 의 이름에 쓸 수 없는 글자가 있거나 너무 깁니다. 영어 소문자, 숫자, 붙임표(-)만 써서 100자 이하로 적어 다시 보내세요.");
		}
		Path folder = folderOf(packId);
		try {
			// 그 Pack 의 판 처리가 끝나기를 기다린 뒤에 적재한다: 판을 처리하는 도중에 정의가 바뀌지 않는다 (D2 AD-331).
			// 그 Pack 의 차례를 먼저 잡고 적재의 차례를 잡는다. 거꾸로 하면 한 Pack 의 판 처리를 기다리는 적재가
			// 다른 Pack 의 적재까지 막는다. 판 처리는 적재의 차례를 잡지 않으므로 서로 기다리는 일이 없다.
			return this.processing.inTurn(packId, () -> {
				this.oneAtATime.lock();
				try {
					return work.apply(folder);
				}
				finally {
					this.oneAtATime.unlock();
				}
			});
		}
		catch (PackInvalidException e) {
			if (e instanceof PackSignatureRejectedException signature) {
				// 서명 때문에 거부한 것과 그 까닭의 갈래를 감사 기록에 남긴다 (D2 AD-490). 문구는 응답으로 간다.
				AuditTrail.detail("rejected", "SIGNATURE");
				AuditTrail.detail("signature", signature.reason().name());
			}
			List<PackProblem> problems = new ArrayList<>();
			for (PackProblem problem : e.problems()) {
				problems.add(new PackProblem(withoutServerPath(problem.file(), folder),
						withoutServerPath(problem.item(), folder), withoutServerPath(problem.message(), folder)));
			}
			throw PackLoadRejectedException.invalid(problems);
		}
		catch (PackChangeRejectedException e) {
			throw PackLoadRejectedException
				.changeRejected(e.reasons().stream().map(reason -> withoutServerPath(reason, folder)).toList());
		}
	}

	/**
	 * 문구에서 서버의 폴더 경로를 가린다 (D7 10절: 응답에 서버의 폴더 경로를 담지 않는다).
	 *
	 * <p>pack 의 문구에 경로가 섞이는 경우가 있다: 상대 주소로 적은 정의는 읽을 때 파일의 자리가 붙고, 읽지 못한 폴더는
	 * 그 경로가 문구에 들어간다. 주소의 꼴(file:)과 경로의 꼴을 모두 가린다. Pack 폴더 안에서의 이름은 남긴다.
	 */
	private static String withoutServerPath(String text, Path folder) {
		Path root = folder.getParent();
		String shown = text;
		// 긴 것부터 가린다: Pack 의 폴더, 그 위의 Pack 폴더.
		for (Path path : new Path[] { folder, root }) {
			String uri = path.toUri().toString();
			String asciiUri = path.toUri().toASCIIString();
			for (String form : new String[] { uri, asciiUri, uri.replaceFirst("/$", ""), asciiUri.replaceFirst("/$", ""),
					path.toString() + path.getFileSystem().getSeparator(), path.toString() }) {
				shown = shown.replace(form, path == folder ? HIDDEN_FOLDER : HIDDEN_ROOT);
			}
		}
		return shown;
	}

	/**
	 * 서버의 Pack 폴더 바로 아래에 놓인, 적재할 수 있는 이름의 폴더 (D2 AD-416). 이름의 글자 코드 순이다.
	 *
	 * <p>폴더 안을 읽지 않는다: Pack 으로 맞는지는 적재할 때 안다. 적재가 받지 않는 이름(영어 소문자, 숫자, 붙임표가
	 * 아닌 글자), 파일, 바로가기는 담지 않는다 (적재도 받지 않는다).
	 *
	 * @return 폴더의 이름. Pack 폴더가 정해져 있지 않거나 그 폴더가 없으면 비어 있다 ({@link #configured()} 로 가린다)
	 */
	List<String> folders() {
		return snapshot().folders();
	}

	/**
	 * Pack 폴더를 쓸 수 있는지와 거기에 놓인 폴더의 이름. 한 번 봐서 함께 준다: 따로 물으면 그 사이에 폴더가 생기거나
	 * 사라져 둘이 어긋날 수 있다.
	 *
	 * @param configured Pack 폴더가 정해져 있고, 있으며, 읽을 수 있는가
	 * @param folders 폴더의 이름. configured 가 거짓이면 비어 있다
	 */
	record Folders(boolean configured, List<String> folders) {
	}

	Folders snapshot() {
		if (!configured()) {
			return new Folders(false, List.of());
		}
		try {
			return new Folders(true, list());
		}
		catch (java.nio.file.NoSuchFileException | java.nio.file.NotDirectoryException
				| java.nio.file.AccessDeniedException e) {
			// 보는 사이에 폴더가 사라졌거나, 폴더는 있는데 서버가 읽을 권한이 없다. 쓸 수 없는 폴더다: 오류가 아니라
			// 정해져 있지 않은 것과 같이 답한다 (화면이 설치 설정을 확인하라고 알린다).
			return new Folders(false, List.of());
		}
		catch (IOException | InvalidPathException e) {
			// 그 밖의 까닭으로 읽지 못했다. 서버 쪽의 문제다. 경로는 기록에만 남긴다.
			throw new IllegalStateException("Pack 폴더를 읽지 못했습니다: " + this.packsDirectory, e);
		}
	}

	private List<String> list() throws IOException {
		try (java.util.stream.Stream<Path> children = Files.list(Path.of(this.packsDirectory).toRealPath())) {
			java.util.TreeSet<String> names = new java.util.TreeSet<>();
			for (Path child : children.toList()) {
				String name = child.getFileName().toString();
				// 바로가기는 따라가지 않는다. 따라간 곳이 Pack 폴더 밖일 수 있다.
				if (isAcceptableName(name) && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
					names.add(name);
				}
			}
			// 받는 이름은 영어 소문자, 숫자, 붙임표뿐이라 글자의 순서가 글자 코드 순이다.
			return List.copyOf(names);
		}
	}

	/** 서버에 Pack 폴더가 정해져 있고 그 폴더가 있는가. */
	boolean configured() {
		try {
			return !this.packsDirectory.isBlank() && Files.isDirectory(Path.of(this.packsDirectory));
		}
		catch (InvalidPathException e) {
			return false;
		}
	}

	/**
	 * 서버의 Pack 폴더에 있는 그 Pack 의 폴더. 읽기만 하는 쪽이 쓴다 (검증 질문을 화면에서 돌리기, D2 AD-422).
	 *
	 * @return 폴더. Pack 폴더가 정해져 있지 않거나, 이름이 받을 수 없는 글자이거나, 그 폴더가 없으면 비어 있다
	 */
	java.util.Optional<Path> folderIfPresent(String packId) {
		if (!isAcceptableName(packId) || !configured()) {
			return java.util.Optional.empty();
		}
		try {
			return java.util.Optional.of(folderOf(packId));
		}
		catch (ApiProblemException e) {
			return java.util.Optional.empty();
		}
	}

	/** 그 이름의 폴더. Pack 폴더 바로 아래에 실제로 있는 폴더여야 한다. */
	private Path folderOf(String packId) {
		if (this.packsDirectory.isBlank()) {
			throw notConfigured();
		}
		try {
			Path root = Path.of(this.packsDirectory);
			if (!Files.isDirectory(root)) {
				throw notConfigured();
			}
			Path realRoot = root.toRealPath();
			Path folder = realRoot.resolve(packId);
			// 바로가기는 따라가지 않는다. 따라간 곳이 Pack 폴더 밖일 수 있다.
			if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || !realRoot.equals(folder.toRealPath().getParent())) {
				throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_FOLDER_NOT_FOUND", "packId",
						"서버의 Pack 폴더에 그 이름의 폴더가 없습니다. Pack 의 이름을 확인하거나, 서버의 Pack 폴더에 Pack 을 둔 뒤 다시 시도하세요.");
			}
			return folder;
		}
		catch (IOException | InvalidPathException e) {
			// 폴더를 읽지 못했다. 서버 쪽의 문제다. 경로는 기록에만 남긴다.
			throw new IllegalStateException("Pack 폴더를 읽지 못했습니다: " + this.packsDirectory, e);
		}
	}

	private static ApiProblemException notConfigured() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_FOLDER_NOT_FOUND", "packId",
				"이 서버에는 Pack 폴더가 정해져 있지 않거나 그 폴더가 없습니다. 설치 설정 tabnit.packs-dir 에 Pack 을 둔 폴더를 적고 서버를 다시 띄운 뒤 시도하세요.");
	}

}
