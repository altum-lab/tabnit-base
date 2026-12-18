package com.altumlab.tabnit.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class TabnitApiApplication {

	static {
		// 이 클래스로 제품을 띄우는 모든 길 (실행 파일, bootRun, 화면 시험의 서버, 검증 실행기)에서 XML 읽기를 막아 둔다.
		XmlSafety.apply();
	}

	public static void main(String[] args) {
		if (AccountCommands.requested(args)) {
			// 서버에서 실행하는 명령 (D7 9절): 사용자 만들기, 막힘 풀기, 비밀번호 바꾸기, 백업과 복원의 감사 기록.
			// HTTP 서버 없이 띄워 일 하나를 하고 끝낸다.
			SpringApplication command = new SpringApplication(TabnitApiApplication.class);
			command.setWebApplicationType(WebApplicationType.NONE);
			org.springframework.context.ConfigurableApplicationContext context = command.run(args);
			try {
				AccountCommands.requireRan(context);
			}
			catch (IllegalStateException e) {
				System.err.println(e.getMessage());
				SpringApplication.exit(context);
				System.exit(2);
			}
			System.exit(SpringApplication.exit(context));
		}
		SpringApplication.run(TabnitApiApplication.class, args);
	}

}
