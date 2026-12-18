package com.altumlab.tabnit.api;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * JDK 의 XML 파서가 밖의 DTD, 개체, 스키마를 읽지 않게 하는 JVM 의 설정 (카드 M-23, M-21).
 *
 * <p>올린 원문 안의 XML 이 서버의 파일이나 내부의 주소를 가리켜도 읽지 않는다. 원문을 읽는 코드 (document)가 먼저 막고, 이
 * 설정은 그 뒤에 남는 둘째 길이다. 컨테이너 이미지의 실행 줄에도 같은 설정이 있다 (겹쳐 둔다): 여기서 걸면 이미지가 아닌
 * 길로 띄운 제품 (개발 서버, 화면 시험의 서버, 검증 실행기)에도 걸린다.
 *
 * <p>거는 자리가 둘이다: 앱의 시작 클래스가 읽힐 때 ({@link TabnitApiApplication}), 그리고 Spring 이 제품을 띄울 때
 * ({@code META-INF/spring.factories} 에 적은 이 클래스: 시작 클래스의 main 을 거치지 않는 길에서도 걸린다).
 *
 * <p>JVM 전체에 걸리는 값이다. 운영하는 사람이 실행 옵션으로 값을 적어 두었으면 그 값을 그대로 두고, 읽기를 여는 값이면
 * 그렇다고 기록한다. JDK 의 것이 아닌 파서에는 듣지 않는다 (지금 제품에는 그런 파서가 없다).
 */
public final class XmlSafety implements ApplicationContextInitializer<ConfigurableApplicationContext> {

	private static final Logger log = LoggerFactory.getLogger(XmlSafety.class);

	/** 비워 두면 어느 길 (file, http 따위)로도 읽지 않는다 (JAXP 의 설정). */
	static final List<String> PROPERTIES = List.of("javax.xml.accessExternalDTD", "javax.xml.accessExternalSchema");

	@Override
	public void initialize(ConfigurableApplicationContext context) {
		apply();
	}

	/** 적지 않은 설정을 비운 값으로 건다. 이미 적은 값은 건드리지 않는다. */
	static void apply() {
		for (String property : PROPERTIES) {
			String given = System.getProperty(property);
			if (given == null) {
				System.setProperty(property, "");
			}
			else if (!given.isEmpty()) {
				log.warn("실행 옵션 {} 에 값이 적혀 있어 그대로 둡니다: XML 을 읽을 때 밖의 것을 읽을 수 있습니다. 뜻한 것이 아니면 그 옵션을 지우세요.", property);
			}
		}
	}

}
