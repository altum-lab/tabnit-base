package com.altumlab.tabnit.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 백업 파일의 폴더를 다룬다 (카드 E-36, D2 AD-564). 백업은 파일 둘이 한 벌이다: {@code 이름.dump} (pg_dump 의 custom 형식)와
 * 그 곁의 {@code 이름.dump.summary} (버전, 지문, 표마다의 행의 수). 설치 스크립트 (bash install.sh backup, 카드 E-13)가 쓰는
 * 것과 같은 꼴이다: 어느 쪽으로 뜬 것이든 어느 쪽으로든 복원한다.
 *
 * <p>데이터베이스를 모른다. 파일을 뜨고 넣는 일은 {@link BackupService} 가 한다.
 */
final class BackupFiles {

	static final String SUMMARY_SUFFIX = ".summary";

	/** 하다 만 파일의 꼬리. 목록에 보이지 않는다. */
	static final String PARTIAL_SUFFIX = ".part";

	/** 파일의 이름: 영어 글자와 숫자로 시작하고, 영어 글자, 숫자, 점, 밑줄, 붙임표로 된 100자 이내에 .dump 로 끝난다. */
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,94}\\.dump");

	private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

	private static final Pattern COUNT_LINE = Pattern.compile("rows\\.([A-Za-z_][A-Za-z_0-9]*)=([0-9]{1,18})");

	private final Optional<Path> dir;

	/**
	 * @param dir 백업 파일을 두는 폴더 (설치 설정 tabnit.backups.dir). 비어 있으면 화면의 백업을 쓸 수 없다
	 */
	BackupFiles(Optional<Path> dir) {
		this.dir = Objects.requireNonNull(dir, "폴더의 설정은 반드시 있어야 합니다").map(Path::toAbsolutePath).map(Path::normalize);
	}

	/** .summary 의 꼴이 틀렸다. */
	static final class InvalidSummaryException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		InvalidSummaryException(String message) {
			super(message);
		}
	}

	/**
	 * 백업 파일의 곁에 두는 것 (.summary): 무엇을 떴는지.
	 *
	 * @param version 백업을 뜬 제품의 버전
	 * @param sha256 백업 파일의 지문 (소문자 16진수 64자)
	 * @param counts 표마다의 행의 수. 표의 이름의 순이다
	 */
	record Summary(String version, String sha256, SortedMap<String, Long> counts) {

		Summary {
			Objects.requireNonNull(version, "버전은 반드시 있어야 합니다");
			Objects.requireNonNull(sha256, "지문은 반드시 있어야 합니다");
			counts = Collections.unmodifiableSortedMap(new TreeMap<>(counts));
		}

		int tables() {
			return this.counts.size();
		}

		long rows() {
			return this.counts.values().stream().mapToLong(Long::longValue).sum();
		}

		/** 설치 스크립트가 쓰는 꼴 그대로 적는다. */
		String format() {
			StringBuilder text = new StringBuilder();
			text.append("version=").append(this.version).append('\n');
			text.append("sha256=").append(this.sha256).append('\n');
			text.append("tables=").append(tables()).append('\n');
			text.append("rows=").append(rows()).append('\n');
			this.counts.forEach((table, count) -> text.append("rows.").append(table).append('=').append(count).append('\n'));
			return text.toString();
		}

		/**
		 * @throws InvalidSummaryException 꼴이 틀렸을 때: 줄이 모자라거나 남는다, 지문이 없다, 적힌 수의 합이 맞지 않는다
		 */
		static Summary parse(String text) {
			String version = null;
			String sha256 = null;
			Long tables = null;
			Long rows = null;
			TreeMap<String, Long> counts = new TreeMap<>();
			for (String line : text.split("\n", -1)) {
				if (line.isEmpty()) {
					continue;
				}
				Matcher count = COUNT_LINE.matcher(line);
				if (count.matches()) {
					if (counts.put(count.group(1), Long.parseLong(count.group(2))) != null) {
						throw new InvalidSummaryException("같은 표의 줄이 둘 있습니다.");
					}
				}
				else if (line.startsWith("version=") && version == null) {
					version = line.substring("version=".length());
				}
				else if (line.startsWith("sha256=") && sha256 == null) {
					sha256 = line.substring("sha256=".length());
				}
				else if (line.matches("tables=[0-9]{1,9}") && tables == null) {
					tables = Long.parseLong(line.substring("tables=".length()));
				}
				else if (line.matches("rows=[0-9]{1,18}") && rows == null) {
					rows = Long.parseLong(line.substring("rows=".length()));
				}
				else {
					throw new InvalidSummaryException("모르는 줄이 있습니다.");
				}
			}
			if (version == null || version.isBlank() || version.length() > 100 || sha256 == null || !SHA256.matcher(sha256).matches()
					|| tables == null || rows == null || counts.isEmpty()) {
				throw new InvalidSummaryException("버전, 지문, 표의 수, 행의 수, 표마다의 행의 수가 모두 있어야 합니다.");
			}
			Summary summary = new Summary(version, sha256, counts);
			if (summary.tables() != tables || summary.rows() != rows) {
				throw new InvalidSummaryException("적힌 표의 수나 행의 수가 표마다의 줄과 맞지 않습니다.");
			}
			return summary;
		}
	}

	/**
	 * 목록의 한 줄.
	 *
	 * @param name 백업 파일의 이름
	 * @param sizeBytes 백업 파일의 크기
	 * @param modifiedAt 백업 파일을 마지막으로 고친 때 (파일 시스템이 적은 것)
	 * @param summary 곁의 파일을 읽은 것. 없거나 꼴이 틀렸으면 null
	 * @param problem 복원할 수 없는 까닭: SUMMARY_MISSING (곁의 파일이 없다), SUMMARY_INVALID (곁의 파일의 꼴이 틀렸다),
	 *        NOT_READABLE (앱이 읽을 권한이 없다). 없으면 null
	 */
	record Entry(String name, long sizeBytes, Instant modifiedAt, Summary summary, String problem) {
	}

	/** 곁의 원문의 묶음과 그 요약의 꼬리 (설치 스크립트가 만드는 것과 같다. D2 AD-606, AD-615). */
	static final String ORIGINALS_SUFFIX = ".originals.tar";

	static final String ORIGINALS_SUMMARY_SUFFIX = ".originals.summary";

	private static final Pattern ORIGINALS_SUMMARY = Pattern.compile("files=(\\d{1,9})\nsha256=([0-9a-f]{64})\n?");

	/**
	 * 백업 파일의 곁의 문서의 원문의 묶음.
	 *
	 * @param files 묶음에 든 원문의 수 (요약에 적힌 것). 읽지 못했으면 null
	 * @param sha256 묶음의 지문 (요약에 적힌 것). 읽지 못했으면 null
	 * @param problem 쓸 수 없는 까닭: ORIGINALS_INCOMPLETE (묶음과 요약 가운데 하나만 있다), ORIGINALS_INVALID (요약의 꼴이
	 *        틀렸다). 없으면 null
	 */
	record Originals(Integer files, String sha256, String problem) {

		/** 요약의 글: 설치 스크립트의 것과 같다. */
		static String format(int files, String sha256) {
			return "files=" + files + "\nsha256=" + sha256 + "\n";
		}
	}

	/** 그 백업의 곁의 원문의 묶음의 자리. */
	Path originalsPath(String name) {
		Path file = path(name);
		return file.resolveSibling(file.getFileName() + ORIGINALS_SUFFIX);
	}

	Path originalsSummaryPath(String name) {
		Path file = path(name);
		return file.resolveSibling(file.getFileName() + ORIGINALS_SUMMARY_SUFFIX);
	}

	/** 그 백업의 곁의 원문의 묶음. 묶음도 요약도 없으면 비어 있다 (원문 없이 뜬 백업이다). */
	Optional<Originals> originals(String name) {
		Path bundle = originalsPath(name);
		Path summaryFile = originalsSummaryPath(name);
		boolean hasBundle = Files.isRegularFile(bundle, java.nio.file.LinkOption.NOFOLLOW_LINKS);
		boolean hasSummary = Files.isRegularFile(summaryFile, java.nio.file.LinkOption.NOFOLLOW_LINKS);
		if (!hasBundle && !hasSummary) {
			return Optional.empty();
		}
		if (!hasBundle || !hasSummary) {
			return Optional.of(new Originals(null, null, "ORIGINALS_INCOMPLETE"));
		}
		try {
			if (Files.size(summaryFile) > 1024) {
				return Optional.of(new Originals(null, null, "ORIGINALS_INVALID"));
			}
			java.util.regex.Matcher read = ORIGINALS_SUMMARY.matcher(Files.readString(summaryFile, StandardCharsets.UTF_8));
			return Optional.of(read.matches() ? new Originals(Integer.valueOf(read.group(1)), read.group(2), null)
					: new Originals(null, null, "ORIGINALS_INVALID"));
		}
		catch (java.nio.charset.MalformedInputException | java.nio.file.AccessDeniedException e) {
			return Optional.of(new Originals(null, null, "ORIGINALS_INVALID"));
		}
		catch (java.nio.file.NoSuchFileException e) {
			// 보는 사이에 요약이 없어졌다.
			return Optional.of(new Originals(null, null, "ORIGINALS_INCOMPLETE"));
		}
		catch (IOException e) {
			throw new UncheckedIOException("원문의 묶음의 요약을 읽지 못했습니다: " + name, e);
		}
	}

	/** 폴더를 정했는가. */
	boolean configured() {
		return this.dir.isPresent();
	}

	/** 파일의 이름으로 받는 꼴인가. 폴더를 벗어나는 글자 (빗금, 점 둘)와 달러 표시는 꼴에 없다. */
	static boolean acceptableName(String name) {
		return name != null && NAME.matcher(name).matches() && !name.contains("..");
	}

	/**
	 * 폴더의 백업. 한 벌이 다 있는 것이 먼저이고 (이름의 거꾸로 순: 날짜로 지은 이름이면 새것부터), 그 뒤에 복원할 수 없는 것이
	 * 이름의 거꾸로 순으로 온다. 하다 만 파일과 이름의 꼴이 아닌 파일은 없다. 폴더를 정하지 않았거나 없으면 비어 있다.
	 */
	List<Entry> list() {
		if (this.dir.isEmpty() || !Files.isDirectory(this.dir.get())) {
			return List.of();
		}
		List<Entry> entries = new ArrayList<>();
		try (Stream<Path> files = Files.list(this.dir.get())) {
			for (Path file : (Iterable<Path>) files::iterator) {
				String name = file.getFileName().toString();
				// 다른 곳을 가리키는 것 (심볼릭 링크)은 백업으로 보지 않는다: 폴더 밖의 파일을 읽어 내주지 않는다.
				if (acceptableName(name) && Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
					entries.add(entry(file, name));
				}
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException("백업 파일의 폴더를 읽지 못했습니다: " + this.dir.get(), e);
		}
		entries.sort((left, right) -> {
			int byProblem = Boolean.compare(left.problem() != null, right.problem() != null);
			return byProblem != 0 ? byProblem : right.name().compareTo(left.name());
		});
		return List.copyOf(entries);
	}

	/** 그 이름의 백업. 이름의 꼴이 아니거나 없으면 비어 있다. */
	Optional<Entry> find(String name) {
		if (this.dir.isEmpty() || !acceptableName(name)) {
			return Optional.empty();
		}
		Path file = this.dir.get().resolve(name);
		return Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? Optional.of(entry(file, name)) : Optional.empty();
	}

	/** 그 이름의 백업 파일의 자리. 이름은 꼴을 지난 것이어야 한다. */
	Path path(String name) {
		if (!acceptableName(name)) {
			throw new IllegalArgumentException("백업 파일의 이름의 꼴이 아닙니다");
		}
		return this.dir.orElseThrow(() -> new IllegalStateException("백업 파일의 폴더를 정하지 않았습니다")).resolve(name);
	}

	/** 곁의 파일 (.summary)의 자리. */
	Path summaryPath(String name) {
		Path file = path(name);
		return file.resolveSibling(file.getFileName() + SUMMARY_SUFFIX);
	}

	private static Entry entry(Path file, String name) {
		try {
			long size = Files.size(file);
			Instant modified = Files.getLastModifiedTime(file).toInstant();
			Path summaryFile = file.resolveSibling(name + SUMMARY_SUFFIX);
			if (!Files.isRegularFile(summaryFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
				return new Entry(name, size, modified, null, "SUMMARY_MISSING");
			}
			// 곁의 파일은 작다: 터무니없이 큰 것은 읽지 않는다.
			if (Files.size(summaryFile) > 1024 * 1024) {
				return new Entry(name, size, modified, null, "SUMMARY_INVALID");
			}
			try {
				return new Entry(name, size, modified, Summary.parse(Files.readString(summaryFile, StandardCharsets.UTF_8)), null);
			}
			catch (InvalidSummaryException | java.nio.charset.MalformedInputException e) {
				return new Entry(name, size, modified, null, "SUMMARY_INVALID");
			}
		}
		catch (java.nio.file.AccessDeniedException e) {
			// 앱이 읽을 권한이 없는 파일이다 (서버 PC 에서 다른 권한으로 둔 것). 목록은 그대로 내고 까닭을 알린다.
			return new Entry(name, 0, Instant.EPOCH, null, "NOT_READABLE");
		}
		catch (IOException e) {
			throw new UncheckedIOException("백업 파일을 읽지 못했습니다: " + name, e);
		}
	}

	/** 파일의 내용의 지문 (SHA-256, 소문자 16진수). */
	static String sha256(Path file) {
		// 다른 곳을 가리키는 것 (심볼릭 링크)은 따라가지 않는다.
		try (InputStream in = new DigestInputStream(Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS),
				MessageDigest.getInstance("SHA-256"))) {
			DigestInputStream digesting = (DigestInputStream) in;
			byte[] buffer = new byte[1 << 16];
			while (digesting.read(buffer) >= 0) {
				// 읽기만 한다: 지문은 읽은 것으로 만들어진다.
			}
			return HexFormat.of().formatHex(digesting.getMessageDigest().digest());
		}
		catch (IOException e) {
			throw new UncheckedIOException("백업 파일의 지문을 만들지 못했습니다: " + file.getFileName(), e);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 을 쓸 수 없습니다", e);
		}
	}

}
