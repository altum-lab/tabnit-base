package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.ActionNotification;
import com.altumlab.tabnit.rules.ActionNotifications;
import com.altumlab.tabnit.rules.NotificationPage;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 수신함의 API (규격의 listNotifications, markNotificationsRead. D7 7절 "수신함", D2 AD-455).
 *
 * <p>로그인한 사람의 알림만 다룬다: 받는 사람은 요청에서 받지 않고 로그인한 사람이다. 남의 수신함을 보는 길이 없다
 * (관리자도 같다). 알림을 만드는 일은 rules 가 조치를 만들거나 바꿀 때 한다. 읽은 때는 서버가 채운다.
 */
@RestController
class NotificationsController {

	/** 한 번에 읽음으로 표시하는 번호의 수의 한도. */
	private static final int MAX_IDS = 500;

	private final ActionNotifications notifications;

	private final Clock clock;

	NotificationsController(ActionNotifications notifications, Clock clock) {
		this.notifications = notifications;
		this.clock = clock;
	}

	/** 규격의 NotificationList. */
	record ListResponse(boolean unreadOnly, int total, int unread, int offset, int limit, List<Item> notifications) {
	}

	/** 규격의 Notification. */
	record Item(long id, String kind, String actionId, String packId, String changeEventId, String inputSourceId,
			String editionId, String actor, Instant createdAt,
			Instant readAt, String title, String body, String mailStatus, Instant mailSentAt) {

		static Item of(ActionNotification notification) {
			return new Item(notification.id(), notification.kind().name(), notification.actionId(), notification.packId(),
					notification.changeEventId(), notification.inputSourceId(), notification.editionId(), notification.actor(),
					notification.createdAt(), notification.readAt(), notification.title(), notification.body(),
					notification.mailStatus().name(), notification.mailSentAt());
		}
	}

	/** 규격의 NotificationReadResult. */
	record ReadResponse(int marked, int unread) {
	}

	@GetMapping("/api/v1/notifications")
	@Audited(action = "listNotifications", params = "unreadOnly")
	ListResponse list(@RequestParam(required = false) String unreadOnly, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit, Authentication authentication) {
		boolean onlyUnread = false;
		if (unreadOnly != null) {
			if (!unreadOnly.equals("true") && !unreadOnly.equals("false")) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_UNREAD_ONLY", "unreadOnly",
						"안 읽은 것만 볼지(unreadOnly)의 값이 틀렸습니다. true 또는 false 를 넣거나 그 항목을 빼고 다시 보내세요.");
			}
			onlyUnread = unreadOnly.equals("true");
		}
		PageRequest page = PageRequest.of(offset, limit);
		NotificationPage found = this.notifications.inbox(me(authentication), onlyUnread, page.offset(), page.limit());
		return new ListResponse(onlyUnread, found.total(), found.unread(), page.offset(), page.limit(),
				found.items().stream().map(Item::of).toList());
	}

	/** 규격의 NotificationCount. */
	record CountResponse(int unread) {
	}

	@GetMapping("/api/v1/notification-count")
	@NotAudited(reason = "화면의 위 띠가 화면을 옮길 때마다 묻는다. 자기 알림의 수만 답하고 내용은 주지 않는다 (D2 AD-274, AD-455)")
	CountResponse count(Authentication authentication) {
		return new CountResponse(this.notifications.unreadCount(me(authentication)));
	}

	@PostMapping("/api/v1/notification-reads")
	@Audited(action = "markNotificationsRead")
	ReadResponse read(@RequestBody Map<String, Object> request, Authentication authentication) {
		String me = me(authentication);
		Object all = request.get("all");
		Object ids = request.get("ids");
		if (all != null && !(all instanceof Boolean)) {
			throw invalid("모두 읽음(all)은 true 또는 false 여야 합니다. all 을 true 로 넣거나 ids 에 번호를 넣어 다시 보내세요.");
		}
		boolean everything = Boolean.TRUE.equals(all);
		if (everything && ids != null) {
			throw invalid("ids 와 all 을 함께 줄 수 없습니다. 둘 가운데 하나만 넣어 다시 보내세요.");
		}
		int marked;
		if (everything) {
			AuditTrail.detail("all", "true");
			marked = this.notifications.markAllRead(me, this.clock.instant());
		}
		else {
			if (!(ids instanceof List<?> given) || given.isEmpty() || given.size() > MAX_IDS) {
				throw invalid("읽음으로 표시할 알림의 번호가 없거나 너무 많습니다. ids 에 번호를 1개에서 " + MAX_IDS
						+ "개까지 넣거나 all 을 true 로 넣어 다시 보내세요.");
			}
			List<Long> wanted = new ArrayList<>();
			for (Object id : given) {
				// 정수만 받는다. 글자나 소수를 정수로 바꿔 받지 않는다.
				if (id instanceof Integer number && number >= 1) {
					wanted.add(number.longValue());
				}
				else if (id instanceof Long number && number >= 1) {
					wanted.add(number);
				}
				else {
					throw invalid("알림의 번호는 1 이상의 정수여야 합니다. 서버가 준 알림의 id 를 그대로 넣어 다시 보내세요.");
				}
			}
			AuditTrail.detail("count", String.valueOf(wanted.size()));
			marked = this.notifications.markRead(me, wanted, this.clock.instant());
		}
		// 남은 안 읽은 수는 저장소에 다시 묻는다: 화면의 위 띠가 이 수로 고친다.
		return new ReadResponse(marked, this.notifications.unreadCount(me));
	}

	private static String me(Authentication authentication) {
		if (authentication == null) {
			// 로그인하지 않은 요청은 여기까지 오지 않는다. 누구의 수신함인지 없이 답하지 않는다.
			throw new IllegalStateException("로그인한 사람 없이 수신함의 요청이 들어왔습니다");
		}
		return authentication.getName();
	}

	private static ApiProblemException invalid(String message) {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTIFICATION_IDS", "ids", message);
	}
}
