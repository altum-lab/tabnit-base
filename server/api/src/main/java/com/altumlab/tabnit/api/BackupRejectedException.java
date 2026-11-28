package com.altumlab.tabnit.api;

/**
 * 백업이나 복원의 확인을 하지 않았거나, 확인했더니 틀렸다 (D2 AD-434, D7 9절). 문구는 무엇이 왜 틀렸고 무엇을 하면
 * 되는지를 담는다.
 */
class BackupRejectedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** 감사 기록의 그 밖의 내용에 적을 것. 없으면 null. */
	private final String auditDetail;

	BackupRejectedException(String message) {
		this(message, null);
	}

	BackupRejectedException(String message, String auditDetail) {
		super(message);
		this.auditDetail = auditDetail;
	}

	String auditDetail() {
		return this.auditDetail;
	}

}
