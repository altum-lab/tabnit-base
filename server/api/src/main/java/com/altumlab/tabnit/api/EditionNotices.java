package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.IngestNotice;

/**
 * 판의 알림을 사용자에게 보일 문구로 푼다 (D7 5절, D2 AD-326, AD-348). link 는 종류와 코드와 값만 돌려준다.
 *
 * <p>문구는 몇 번째 행의 무엇이 왜 걸렸는지와 무엇을 하면 되는지를 적는다. 판은 이미 받아들여졌다: 알림은 그
 * 가운데 넣지 않았거나 다르게 넣은 것을 알린다. 문구를 따로 두지 않은 코드는 코드와 값을 그대로 넣은 문구로 낸다.
 * 화면이 가르는 데는 종류와 코드를 쓴다. 판을 통째로 거부할 때의 문구는 {@link EditionRejections} 에 있다.
 */
final class EditionNotices {

	private static final String FIX_ROW = " 그 행을 고친 판을 다시 올리세요.";

	private EditionNotices() {
	}

	static String message(IngestNotice notice) {
		String row = notice.rowNo() + "번째 행";
		String subject = notice.subject() == null || notice.subject().isEmpty() ? null : notice.subject();
		String detail = notice.detail() == null || notice.detail().isEmpty() ? null : notice.detail();
		// 열 이름이 없는 알림도 말이 되게 적는다.
		String column = subject == null ? " 열" : " " + subject + " 열";
		String value = detail == null ? "" : " (" + detail + ")";
		return switch (notice.code()) {
			// 건너뛴 행: 그 행은 넣지 않았다.
			case "BLANK_KEY" -> row + "을 건너뛰었습니다. 키가 되는" + column + "이(가) 비어 있습니다." + FIX_ROW;
			case "KEY_TOO_LONG" -> row + "을 건너뛰었습니다. 키가 되는" + column + "의 값이 너무 깁니다" + value
					+ ". 키를 줄여" + FIX_ROW;
			case "REMOVE_UNKNOWN_KEY" -> row + "을 건너뛰었습니다. 지운다고 적은 키가 바로 앞 판에 없습니다" + value
					+ ". 이미 지워졌거나 키가 틀렸습니다. 키를 확인하세요.";
			case "INVALID_CHANGE_MARK" -> row + "을 건너뛰었습니다." + column + "의 값을 알 수 없습니다" + value
					+ ". 넣거나 고치려면 비우거나 UPSERT, 지우려면 REMOVE 를 적어" + FIX_ROW;
			case "DUPLICATE_ITEM_KEY" -> row + "을 건너뛰었습니다. 같은 키의 행이 파일에 둘 이상 있습니다" + value
					+ ". 어느 것이 맞는지 정해 하나만 남기고" + FIX_ROW;
			case "VALUE_WITHOUT_KEY" -> row + "을 건너뛰었습니다." + column + "이(가) 비어 있는데 그 개체의 값은 적혀 있습니다."
					+ " 키를 적거나 값을 지우고" + FIX_ROW;
			case "INVALID_VALUE" -> row + "을 건너뛰었습니다." + column + "의 값을 읽을 수 없습니다" + value
					+ ". 그 열의 형식에 맞게 고치고" + FIX_ROW;
			case "INVALID_PERIOD" -> row + "을 건너뛰었습니다." + column + "의 종료일이 시작일보다 뒤가 아닙니다" + value
					+ ". 날짜를 고치고" + FIX_ROW;
			case "SELF_RELATION" -> row + "을 건너뛰었습니다." + column + "이(가) 자기 자신을 가리킵니다" + value
					+ ". 가리키는 대상을 고치고" + FIX_ROW;
			case "CELL_COUNT_MISMATCH" -> row + "을 건너뛰었습니다. 칸의 수가 열 이름의 수와 다릅니다" + value
					+ ". 쉼표와 큰따옴표를 확인하고" + FIX_ROW;
			case "TEXT_AFTER_QUOTE" -> row + "을 건너뛰었습니다. 닫는 큰따옴표 뒤에 글자가 이어집니다. 큰따옴표를 확인하고"
					+ FIX_ROW;
			case "FORMULA_WITHOUT_RESULT" -> row + "을 건너뛰었습니다." + column + "의 칸이 수식인데 파일에 계산 결과가 저장되어"
					+ " 있지 않습니다. 엑셀에서 파일을 열어 다시 저장하거나 값을 직접 적고" + FIX_ROW;
			case "CELL_ERROR" -> row + "을 건너뛰었습니다." + column + "의 칸이 오류 값입니다" + value
					+ ". 그 칸의 수식이나 값을 고치고" + FIX_ROW;
			case "INVALID_CHARACTER" -> row + "을 건너뛰었습니다. 쓸 수 없는 글자가 들어 있습니다. 그 글자를 빼고" + FIX_ROW;
			// JSON 파일 (D6 7절 "JSON 파일", D2 AD-482). 행은 목록에서 그 객체가 몇째인가다.
			case "NOT_AN_OBJECT" -> row + "을 건너뛰었습니다. 목록의 그 자리가 객체 ({ ... })가 아닙니다. 행마다 객체 하나로 적고"
					+ FIX_ROW;
			case "DUPLICATE_NAME" -> row + "을 건너뛰었습니다. 한 객체에 같은 이름이 두 번 나옵니다" + value
					+ ". 이름을 하나만 남기고" + FIX_ROW;
			case "BLANK_NAME" -> row + "을 건너뛰었습니다. 이름이 빈 항목이 있습니다. 이름을 적거나 그 항목을 빼고" + FIX_ROW;
			case "NESTED_VALUE" -> row + "을 건너뛰었습니다." + column + "의 값이 객체나 목록입니다. 값은 글자, 수, 참·거짓 가운데"
					+ " 하나로 적고" + FIX_ROW;
			case "NUMBER_TOO_LONG" -> row + "을 건너뛰었습니다." + column + "의 수가 너무 깁니다 (지수를 풀어 64자까지 받습니다)."
					+ " 수를 고치고" + FIX_ROW;
			// 참조로만 만들어진 개체: 넣었다. 확인해 달라는 알림이다 (D2 AD-138, AD-378).
			case "NO_ATTRIBUTE_VALUES" -> row + "이 가리키는 개체" + target(subject) + " 에 속성 값이 하나도 없습니다."
					+ " 식별자를 잘못 적은 것이 아닌지 확인하세요. 그 개체의 자료를 아직 올리지 않았으면 올리세요:"
					+ " 올린 뒤의 판에서는 이 알림이 나오지 않습니다.";
			// 넣지 않은 값: 행의 나머지는 넣었다.
			case "CONFLICTING_VALUES" -> row + "의" + target(subject) + " 값을 넣지 않았습니다. 이 판의 다른 행이 같은 것을 다른 값이나"
					+ " 겹치는 다른 기간으로 적었습니다" + value + ". 어느 것이 맞는지 정해 고친 판을 다시 올리세요.";
			case "CONFLICTING_PERIODS" -> row + "의" + target(subject) + " 관계를 넣지 않았습니다. 이 판의 다른 행이 같은 관계를"
					+ " 겹치는 다른 기간으로 적었습니다" + value + ". 기간을 정해 고친 판을 다시 올리세요.";
			case "OVERLAPS_STORED_VALUE" -> row + "의" + target(subject) + " 값을 넣지 않았습니다. 이미 있는 값과 기간이 겹칩니다"
					+ value + ". 기간을 고치거나, 이미 있는 값을 넣은 입력 자료의 새 판으로 그 값을 끝낸 뒤 다시 올리세요.";
			// 관계의 등록 (카드 C-27, D2 AD-535). 등록이 자동으로 끝낸 관계와, 등록이 끝낸 관계를 여전히 적은 파일의 판.
			case "SAME_RELATION" -> "같은 관계" + named(subject) + "를 다시 등록해, 앞의 것을 이 등록의 적용일로 끝내고 그 날부터 새로"
					+ " 넣었습니다" + value + ".";
			case "ENDED" -> "관계" + named(subject) + "를 끝내기로 이 날에 끝냈습니다" + value + ".";
			case "REPLACED" -> "바꾸는 등록이어서 같은 출발의 같은 유형의 관계" + named(subject) + "를 이 등록의 적용일로 끝냈습니다" + value
					+ ".";
			case "ENDED_BY_REGISTRATION" -> row + "의" + target(subject) + " 관계를 넣지 않았습니다. 관계의 등록이 이 관계를 끝냈습니다"
					+ value + ". 등록이 끝낸 관계를 이 판이 되살리지 않습니다. 파일에서 그 관계를 빼면 이 알림이 없어집니다. 파일이 적은 대로"
					+ " 다시 넣으려면 그 개체의 관계의 화면에서 \"파일에 맡기기\"를 하세요.";
			// 직접 등록한 개체의 값 (카드 C-28, D2 AD-534): 파일의 판이 다른 값을 가져왔다. 조용히 덮지 않는다.
			case "DIRECTLY_REGISTERED_VALUE" -> row + "의" + target(subject) + " 값을 넣지 않았습니다. 그 개체는 직접 등록한 것이고"
					+ " 이 판이 다른 값을 가져왔습니다" + value + ". 직접 등록한 값을 그대로 둡니다. 파일의 값을 직접 등록한 값에 맞추거나"
					+ " 파일에서 그 값을 빼면 이 알림이 없어집니다. 직접 등록한 값을 고치는 길은 아직 없습니다.";
			// 다르게 넣은 기간.
			case "STARTS_AT_EFFECTIVE_DATE" -> row + "의" + named(subject) + "을(를) 적힌 시작일이 아니라 이 판의 적용일부터 넣었습니다"
					+ value + ". 지난 날짜로는 고쳐 넣지 않습니다. 뜻한 것이 맞는지 확인하세요.";
			case "ALREADY_PAST" -> row + "의" + named(subject) + "을(를) 넣지 않았습니다. 적힌 기간이 이 판의 적용일보다 앞에서 끝납니다"
					+ value + ". 지난 기간은 고쳐 넣지 않습니다. 그 행이 더 필요 없으면 파일에서 빼세요.";
			// 격리한 행: 그 행은 넣지 않았다. 값은 "score=…; threshold=…; failed=…" 이다 (D5 5절 edition_notice).
			case "BELOW_THRESHOLD" -> row + "을 넣지 않고 격리했습니다. 품질의 점수가 이 입력 자료의 기준에 못 미칩니다"
					+ belowThreshold(detail) + ". 격리된 행의 목록에서 승인하거나 반려하세요. 값을 고쳐 다음 판에 담아 올려도"
					+ " 됩니다.";
			// 남긴 판정으로 자동으로 처리한 행 (카드 C-29). 값은 "rule=번호; score=…; threshold=…; failed=…" 이다.
			case "RULE_APPROVED" -> row + "은 품질의 점수가 기준에 못 미치지만 남긴 판정 (승인)에 따라 넣었습니다. 값: " + detail
					+ ". 그 판정은 격리된 행의 화면의 남긴 판정에서 보고 끌 수 있습니다.";
			case "RULE_REJECTED" -> row + "을 남긴 판정 (반려)에 따라 넣지 않았습니다. 값: " + detail
					+ ". 그 판정은 격리된 행의 화면의 남긴 판정에서 보고 끌 수 있습니다.";
			default -> row + "에 알림이 있습니다. 이유의 코드: " + notice.code() + (subject == null ? "" : ", 대상: " + subject)
					+ (detail == null ? "" : ", 값: " + detail) + ". 그 행을 확인하세요.";
		};
	}

	/**
	 * 격리한 행의 알림의 값 ("score=0.50; threshold=0.85; failed=속성|속성")을 사람이 읽는 글로 옮긴다. 그 모양이 아니면
	 * 값을 그대로 보인다.
	 */
	private static String belowThreshold(String detail) {
		if (detail == null) {
			return "";
		}
		String[] parts = detail.split("; ", 3);
		if (parts.length != 3 || !parts[0].startsWith("score=") || !parts[1].startsWith("threshold=")
				|| !parts[2].startsWith("failed=")) {
			return " (" + detail + ")";
		}
		return " (점수 " + parts[0].substring("score=".length()) + ", 기준 " + parts[1].substring("threshold=".length())
				+ ", 제약을 어긴 속성: " + String.join(", ", joined(parts[2].substring("failed=".length()))) + ")";
	}

	/**
	 * 식별자와 같은 규칙으로 이은 글자를 푼다 (D5: 세로 막대로 잇고, 값 안의 세로 막대와 역빗금 앞에는 역빗금을 붙인다).
	 * 알림의 값을 사람이 읽는 글로 옮기는 데만 쓴다.
	 */
	private static java.util.List<String> joined(String text) {
		java.util.List<String> parts = new java.util.ArrayList<>();
		StringBuilder part = new StringBuilder();
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\\' && i + 1 < text.length()) {
				part.append(text.charAt(++i));
			}
			else if (c == '|') {
				parts.add(part.toString());
				part.setLength(0);
			}
			else {
				part.append(c);
			}
		}
		parts.add(part.toString());
		return parts;
	}

	/** 어느 개체의 무엇인지를 그것만으로 가리킬 때. 없으면 "값"이라고 적는다. */
	private static String named(String subject) {
		return subject == null ? " 값" : " " + subject;
	}

	/** 어느 개체의 무엇인지. 없으면 적지 않는다. */
	private static String target(String subject) {
		return subject == null ? "" : " " + subject;
	}
}
