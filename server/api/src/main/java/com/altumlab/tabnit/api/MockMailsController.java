package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.ActionNotification;
import com.altumlab.tabnit.rules.ActionNotifications;
import com.altumlab.tabnit.rules.MailDelivery;
import com.altumlab.tabnit.rules.MockMailPage;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 모의 발송함의 API (규격의 listMockMails. D7 7절 "모의 발송함", D2 AD-508).
 *
 * <p>설치 설정으로 메일의 모의 발송을 켠 동안 생긴 알림마다 한 줄이다: 받는 사람, 제목, 내용, 보낸 때. 실제로 나간 메일은
 * 없다. 받는 사람을 가리지 않고 모두 준다 (남의 알림의 내용이 들어 있다): 시스템 권한이 있어야 한다. 읽기만 한다.
 */
@RestController
class MockMailsController {

	static final String PATH = "/api/v1/mock-mails";

	private final ActionNotifications notifications;

	private final boolean enabled;

	MockMailsController(ActionNotifications notifications, MailDelivery mailDelivery) {
		this.notifications = notifications;
		this.enabled = mailDelivery == MailDelivery.MOCK;
	}

	/** 규격의 MockMailList. */
	record ListResponse(boolean enabled, int total, int offset, int limit, List<Item> mails) {
	}

	/** 규격의 MockMail. */
	record Item(long id, String recipient, String kind, String actionId, String packId, String changeEventId, String inputSourceId,
			String editionId, String title, String body, Instant sentAt, String mailStatus) {
		static Item of(ActionNotification notification) {
			return new Item(notification.id(), notification.recipient(), notification.kind().name(), notification.actionId(),
					notification.packId(), notification.changeEventId(), notification.inputSourceId(), notification.editionId(),
					notification.title(), notification.body(),
					notification.mailSentAt(), notification.mailStatus().name());
		}
	}

	@GetMapping(PATH)
	@Audited(action = "listMockMails")
	ListResponse list(@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		PageRequest page = PageRequest.of(offset, limit);
		MockMailPage found = this.notifications.mockMails(page.offset(), page.limit());
		// 지금 꺼져 있어도 켜져 있던 동안의 모의 발송은 그대로 보인다. 지금의 설정은 enabled 로 알린다.
		return new ListResponse(this.enabled, found.total(), page.offset(), page.limit(),
				found.items().stream().map(Item::of).toList());
	}

}
