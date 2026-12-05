package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccountDetail;
import com.altumlab.tabnit.common.UserAccounts;
import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.rules.ActionNotifications;
import com.altumlab.tabnit.rules.ChangeNotice;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 누구에게 알릴지를 정하고 변동이 감지된 판을 알린다 (카드 E-35, D2 AD-560).
 *
 * <p>순서만 잡는다: 받는 사람은 common 의 사용자에서 읽고 (역할로 고른다), 알림은 rules 가 만든다. rules 는 사용자와 역할을
 * 모르고 link 는 알림을 모른다. 받는 사람은 쓰고 있는 계정뿐이다. 차례는 아이디의 글자 코드 순이다 (common 이 준 그대로).
 */
class ChangeNotices {

	private static final Logger log = LoggerFactory.getLogger(ChangeNotices.class);

	/** 변동이 감지된 판의 알림을 받는 역할: 규칙 관리자와 데이터 관리자. */
	private static final Set<Role> CHANGE_WATCHERS = Set.of(Role.RULE_MANAGER, Role.DATA_MANAGER);

	/** 조치의 완료의 알림을 (담당자와 확정한 사람에 더해) 받는 역할: 규칙 관리자. */
	private static final Set<Role> COMPLETION_WATCHERS = Set.of(Role.RULE_MANAGER);

	private final UserAccounts accounts;

	private final ActionNotifications notifications;

	ChangeNotices(UserAccounts accounts, ActionNotifications notifications) {
		this.accounts = Objects.requireNonNull(accounts, "사용자의 저장소는 반드시 있어야 합니다");
		this.notifications = Objects.requireNonNull(notifications, "알림의 저장소는 반드시 있어야 합니다");
	}

	/** 조치가 완료될 때 함께 알릴 사람들. 완료할 때마다 rules 가 묻는다. */
	List<String> completionWatchers() {
		return holders(COMPLETION_WATCHERS);
	}

	/**
	 * 받아들인 판에서 변동이 나왔으면 알린다: 판마다 받는 사람마다 하나다. 변동이 없으면 아무것도 하지 않는다.
	 *
	 * <p>알리지 못해도 판을 올린 결과는 그대로다: 판과 그 변동의 처리는 이미 저장됐다. 알리지 못한 것은 기록에 남긴다
	 * (그 알림은 다시 만들어지지 않는다).
	 *
	 * @param changes 그 판의 변동 이벤트
	 * @param actor 그 판을 넣은 사람. 사람이 넣은 것이 아니면 null
	 */
	void detected(Edition edition, List<ChangeEvent> changes, String actor) {
		int added = 0;
		int changed = 0;
		int removed = 0;
		for (ChangeEvent change : changes) {
			// 종류가 늘면 여기서 컴파일이 멈춘다: 세지 않고 지나가지 않는다.
			int[] counted = switch (change.kind()) {
				case ADDED -> new int[] { 1, 0, 0 };
				case CHANGED -> new int[] { 0, 1, 0 };
				case REMOVED -> new int[] { 0, 0, 1 };
			};
			added += counted[0];
			changed += counted[1];
			removed += counted[2];
		}
		if (added + changed + removed == 0) {
			// 변동이 없는 판이거나, 그 판의 변동을 읽지 못해 비어 온 것이다 (읽지 못한 까닭은 읽는 쪽이 기록에 남긴다).
			log.info("판 {} 은 알릴 변동이 없습니다.", edition.id());
			return;
		}
		try {
			this.notifications.changeDetected(new ChangeNotice(edition.packId(), edition.inputSourceId(), edition.id(),
					edition.editionNo(), edition.effectiveDate(), added, changed, removed, actor), holders(CHANGE_WATCHERS),
					edition.receivedAt());
		}
		catch (RuntimeException e) {
			log.error("판 {} 의 변동을 알리지 못했습니다. 판과 변동의 처리는 저장되어 있습니다.", edition.id(), e);
		}
	}

	private List<String> holders(Set<Role> roles) {
		return this.accounts.list().stream()
			.filter(UserAccountDetail::active)
			.filter(account -> account.roles().stream().anyMatch(roles::contains))
			.map(UserAccountDetail::loginId)
			.toList();
	}

}
