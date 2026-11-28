package com.altumlab.tabnit.api;

/**
 * 백업이나 복원의 감사 기록을 남기지 않았다 (D2 AD-435, D7 9절). 문구는 무엇이 왜 틀렸고 무엇을 하면 되는지를 담는다.
 */
class BackupRejectedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	BackupRejectedException(String message) {
		super(message);
	}

}
