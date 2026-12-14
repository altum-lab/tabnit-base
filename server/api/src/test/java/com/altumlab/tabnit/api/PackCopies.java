package com.altumlab.tabnit.api;

import com.altumlab.tabnit.pack.PackLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javax.sql.DataSource;

/** 시험용 Pack 의 사본을 식별자를 바꿔 적재한다. 시험마다 다른 식별자를 써서 서로 섞이지 않게 한다. */
final class PackCopies {

	static final Path SOURCE = Path.of("../../packs/test-mini");

	private PackCopies() {
	}

	/**
	 * @param temp 사본을 둘 임시 폴더
	 * @param change 정의 파일(.ttl)의 내용을 고치는 법. 고치지 않으려면 그대로 돌려준다
	 * @return 사본의 폴더. 자료 파일(data/)도 들어 있다
	 */
	/** 규칙 하나의 기한을 날짜로 담을 수 없게 고칠 때 찾는 글. 시험용 Pack 의 규칙 파일에 한 번 있어야 한다. */
	private static final String DUE_IN_DAYS = "tabnit:dueInDays 14 .";

	/**
	 * 시험용 Pack 의 규칙 하나의 기한을 날짜로 담을 수 없게 고친다. 그 규칙에 걸리는 변동이 실패한다.
	 * 다른 정의 파일은 그대로 둔다. 시험용 Pack 이 바뀌어 고칠 곳이 없어졌으면 조용히 지나가지 않게, 쓰는 쪽이
	 * {@link #requireUnstorableDueDate} 로 확인한다.
	 */
	static String unstorableDueDate(String text) {
		return text.replace(DUE_IN_DAYS, "tabnit:dueInDays 2147483647 .");
	}

	/** 시험용 Pack 에 고칠 곳이 있는지 본다. 없으면 실패를 만드는 시험이 엉뚱한 곳에서 깨진다. */
	static void requireUnstorableDueDate() throws IOException {
		String rules = Files.readString(SOURCE.resolve("rules/rules.ttl"), StandardCharsets.UTF_8);
		if (!rules.contains(DUE_IN_DAYS)) {
			throw new IllegalStateException("시험용 Pack 의 규칙 파일에 \"" + DUE_IN_DAYS
					+ "\" 가 없습니다. 실패를 만드는 시험이 고칠 곳이 없어졌습니다. PackCopies 의 DUE_IN_DAYS 를 고치세요.");
		}
	}

	static Path load(DataSource dataSource, Path temp, String packId, UnaryOperator<String> change) throws IOException {
		// 폴더의 이름이 Pack 의 식별자와 같아야 한다.
		Path copy = copyInto(temp.resolve(String.valueOf(System.nanoTime())), packId, change);
		new PackLoader(dataSource).load(copy, Instant.parse("2026-07-01T00:00:00Z"));
		return copy;
	}

	/** 시험용 Pack 에 적힌 버전의 글. 사본에서는 이 자리에 사본의 버전을 적는다. */
	private static final String SOURCE_VERSION = "tabnit:packVersion \"1.1.0\"";

	private static final java.util.Map<String, String> CONTENTS = new java.util.HashMap<>();

	private static final java.util.Map<String, Integer> VERSIONS = new java.util.HashMap<>();

	/**
	 * 사본을 만들기만 하고 적재하지 않는다. 이미 있으면 정의 파일을 덮어쓴다.
	 *
	 * @param parent 사본의 폴더를 둘 곳. 그 아래에 Pack 의 식별자와 같은 이름의 폴더가 생긴다
	 */
	static Path copyInto(Path parent, String packId, UnaryOperator<String> change) throws IOException {
		Path copy = parent.resolve(packId);
		// 내용을 고친 Pack 은 버전을 올려야 다시 적재된다 (D2 AD-458). 그 식별자로 앞에 만든 사본과 정의 파일이 다르면
		// 버전을 하나 올리고, 같으면 그대로 둔다.
		StringBuilder content = new StringBuilder();
		try (Stream<Path> files = Files.walk(SOURCE)) {
			for (Path source : files.sorted().toList()) {
				if (source.toString().endsWith(".ttl")) {
					content.append(source.getFileName()).append('\n')
						.append(change.apply(Files.readString(source, StandardCharsets.UTF_8))).append('\n');
				}
			}
		}
		String version;
		synchronized (VERSIONS) {
			if (!content.toString().equals(CONTENTS.put(packId, content.toString()))) {
				VERSIONS.merge(packId, 1, Integer::sum);
			}
			version = String.valueOf(VERSIONS.get(packId));
		}
		try (Stream<Path> files = Files.walk(SOURCE)) {
			for (Path source : files.toList()) {
				Path target = copy.resolve(SOURCE.relativize(source).toString());
				if (Files.isDirectory(source)) {
					Files.createDirectories(target);
				}
				else if (source.toString().endsWith(".ttl")) {
					Files.writeString(target,
							change.apply(Files.readString(source, StandardCharsets.UTF_8)).replace("test-mini", packId)
								.replace(SOURCE_VERSION, "tabnit:packVersion \"" + version + "\""),
							StandardCharsets.UTF_8);
				}
				else {
					Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				}
			}
		}
		return copy;
	}
}
