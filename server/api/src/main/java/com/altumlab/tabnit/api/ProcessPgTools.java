package com.altumlab.tabnit.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 앱이 도는 곳에 놓인 pg_dump, pg_restore 를 부른다 (카드 E-36, D2 AD-564). 앱의 이미지에 PostgreSQL 의 클라이언트 도구를
 * 넣어 둔다. 비밀번호는 명령의 인자가 아니라 환경 변수로 넘긴다: 프로세스의 목록에 보이지 않는다.
 */
final class ProcessPgTools implements PgTools {

	private static final Logger log = LoggerFactory.getLogger(ProcessPgTools.class);

	private final BackupService.Address address;

	/** 도구가 놓인 폴더. 비어 있으면 실행 경로에서 찾는다. */
	private final String binDir;

	/** 도구 하나에 주는 시간. 넘으면 죽이고 실패로 친다. */
	private final long timeoutSeconds;

	ProcessPgTools(BackupService.Address address, String binDir, long timeoutSeconds) {
		this.address = address;
		this.binDir = binDir == null ? "" : binDir.strip();
		this.timeoutSeconds = timeoutSeconds;
	}

	@Override
	public void dump(String database, String snapshotId, Path target) throws Failure {
		run("pg_dump", connection(database, List.of("--format=custom", "--snapshot=" + snapshotId, "--file=" + target)));
	}

	@Override
	public void check(Path file) throws Failure {
		run("pg_restore", List.of("--list", file.toString()));
	}

	@Override
	public void restore(String database, Path file, String username, String password) throws Failure {
		// 주인과 권한의 문장은 넣지 않는다: 넣는 계정의 것이 된다. 설명 (comment)의 문장도 넣지 않는다: 확장의 설명은 그 확장의
		// 주인만 달 수 있어 권한 낮은 계정으로는 실패한다 (확장은 부르는 쪽이 먼저 켜 둔다. D2 AD-612). 넣어 본 데이터베이스는
		// 끼우지 않으므로 설명은 쓰이지 않는다.
		run("pg_restore", List.of("--host=" + this.address.host(), "--port=" + this.address.port(), "--username=" + username,
				"--dbname=" + database, "--no-password", "--no-owner", "--no-acl", "--no-comments", "--exit-on-error", "--single-transaction",
				file.toString()), password);
	}

	private List<String> connection(String database, List<String> rest) {
		List<String> arguments = new ArrayList<>(List.of("--host=" + this.address.host(), "--port=" + this.address.port(),
				"--username=" + this.address.username(), "--dbname=" + database, "--no-password"));
		arguments.addAll(rest);
		return arguments;
	}

	private void run(String tool, List<String> arguments) throws Failure {
		run(tool, arguments, this.address.password());
	}

	private void run(String tool, List<String> arguments, String password) throws Failure {
		List<String> command = new ArrayList<>();
		command.add(this.binDir.isEmpty() ? tool : Path.of(this.binDir, tool).toString());
		command.addAll(arguments);
		java.nio.file.Path printed;
		try {
			printed = java.nio.file.Files.createTempFile("tabnit-pg-tool", ".log");
		}
		catch (IOException e) {
			throw new Failure(tool + " 가 낸 글을 받아 둘 파일을 만들지 못했습니다", e);
		}
		try {
			// 도구가 낸 글은 파일로 받는다: 글이 많아도 도구가 막히지 않고, 끝나지 않는 도구를 제한 시간에 죽일 수 있다.
			ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(printed.toFile());
			if (password != null) {
				builder.environment().put("PGPASSWORD", password);
			}
			Process process;
			try {
				process = builder.start();
			}
			catch (IOException e) {
				throw new Failure(tool + " 를 실행하지 못했습니다 (도구가 없거나 실행할 수 없습니다)", e);
			}
			try {
				if (!process.waitFor(this.timeoutSeconds, TimeUnit.SECONDS)) {
					process.destroyForcibly();
					throw new Failure(tool + " 가 제한 시간 " + this.timeoutSeconds + "초 안에 끝나지 않았습니다");
				}
			}
			catch (InterruptedException e) {
				process.destroyForcibly();
				Thread.currentThread().interrupt();
				throw new Failure(tool + " 를 기다리다 멈췄습니다", e);
			}
			if (process.exitValue() != 0) {
				// 도구가 낸 글은 기록에만 남긴다: 사용자에게 보이지 않는다. 끝의 조금만 둔다.
				String text;
				try {
					text = new String(java.nio.file.Files.readAllBytes(printed), StandardCharsets.UTF_8);
				}
				catch (IOException e) {
					text = "(도구가 낸 글을 읽지 못했습니다)";
				}
				log.error("{} 가 실패로 끝났습니다 (종료 코드 {}): {}", tool, process.exitValue(),
						text.length() > 2000 ? text.substring(text.length() - 2000) : text);
				throw new Failure(tool + " 가 실패로 끝났습니다 (종료 코드 " + process.exitValue() + ")");
			}
		}
		finally {
			try {
				java.nio.file.Files.deleteIfExists(printed);
			}
			catch (IOException e) {
				log.warn("도구가 낸 글을 받아 둔 파일을 지우지 못했습니다: {}", printed);
			}
		}
	}

}
