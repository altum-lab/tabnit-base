package com.altumlab.tabnit.api;

import java.nio.file.Path;

/**
 * 데이터베이스를 파일로 뜨고 파일을 데이터베이스에 넣는 도구 (PostgreSQL 의 pg_dump, pg_restore. 카드 E-36, D2 AD-564).
 * 제품에서는 앱의 이미지에 넣은 도구를 부른다 ({@link ProcessPgTools}). 시험은 다른 길로 같은 도구를 부른다.
 */
interface PgTools {

	/** 도구가 실패로 끝났다. 도구가 낸 글은 사용자에게 보이지 않는다: 기록에만 남긴다. */
	final class Failure extends Exception {

		private static final long serialVersionUID = 1L;

		Failure(String message) {
			super(message);
		}

		Failure(String message, Throwable cause) {
			super(message, cause);
		}
	}

	/**
	 * 데이터베이스를 custom 형식의 파일로 뜬다.
	 *
	 * @param snapshotId 이 시점의 것을 뜬다 (pg_export_snapshot 이 준 것). 그 시점을 쥔 트랜잭션은 부르는 쪽이 열어 둔다
	 */
	void dump(String database, String snapshotId, Path target) throws Failure;

	/** 뜬 파일을 한 번 읽어 본다: 잘렸거나 상한 파일이면 실패다. 데이터베이스에 붙지 않는다. */
	void check(Path file) throws Failure;

	/**
	 * 파일을 그 데이터베이스에 넣는다. 한 트랜잭션으로, 하나라도 틀리면 그만둔다.
	 *
	 * @param username 이 계정으로 붙어 넣는다. 파일 안의 SQL 은 이 계정의 권한으로 실행된다: 권한 낮은 계정을 준다
	 * @param password 그 계정의 비밀번호
	 */
	void restore(String database, Path file, String username, String password) throws Failure;

}
