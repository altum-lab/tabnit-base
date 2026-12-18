package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.xml.parsers.SAXParserFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.xml.sax.helpers.DefaultHandler;

import com.sun.net.httpserver.HttpServer;

/**
 * 제품을 어떻게 띄워도 제품 안의 XML 읽기가 밖의 DTD, 개체, 스키마를 읽지 않는다 (카드 M-23).
 *
 * <p>컨테이너 이미지의 실행 줄에만 있던 설정 (카드 M-21)을 제품이 뜰 때 건다. 거는 자리가 둘이다: 앱의 시작 클래스가 읽힐 때,
 * 그리고 Spring 이 제품을 띄울 때 (검증 실행기처럼 시작 클래스의 main 을 거치지 않는 길). 시험마다 설정을 지우고 시작하고,
 * 끝나면 앞의 값으로 되돌린다 (JVM 전체의 값이다).
 */
class XmlSafetyTests {

	private final Map<String, String> before = new LinkedHashMap<>();

	@BeforeEach
	void clear() {
		for (String property : XmlSafety.PROPERTIES) {
			this.before.put(property, System.getProperty(property));
			System.clearProperty(property);
		}
	}

	@AfterEach
	void restore() {
		this.before.forEach((property, value) -> {
			if (value == null) {
				System.clearProperty(property);
			}
			else {
				System.setProperty(property, value);
			}
		});
	}

	@Test
	void 거는_설정은_밖의_DTD_와_스키마의_둘이다() {
		assertThat(XmlSafety.PROPERTIES).containsExactly("javax.xml.accessExternalDTD", "javax.xml.accessExternalSchema");
	}

	@Test
	void 앱의_시작_클래스가_읽히면_설정이_걸린다() throws Exception {
		// 이 JVM 에서 그 클래스가 이미 읽혔을 수 있다: 새 클래스 로더로 처음부터 읽는다.
		List<URL> classpath = new ArrayList<>();
		for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
			classpath.add(new File(entry).toURI().toURL());
		}
		try (URLClassLoader fresh = new URLClassLoader(classpath.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
			Class.forName(TabnitApiApplication.class.getName(), true, fresh);
		}

		for (String property : XmlSafety.PROPERTIES) {
			assertThat(System.getProperty(property)).as(property).isEmpty();
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class Nothing {
	}

	@Test
	void 시작_클래스의_main_을_거치지_않고_Spring_으로_띄워도_설정이_걸린다() {
		// 검증 실행기가 제품을 띄우는 길이다 (SpringApplicationBuilder). 여기서는 아무것도 없는 구성으로 띄워 본다.
		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Nothing.class).web(WebApplicationType.NONE)
			.bannerMode(Banner.Mode.OFF)
			.run()) {
			for (String property : XmlSafety.PROPERTIES) {
				assertThat(System.getProperty(property)).as(property).isEmpty();
			}
		}
	}

	@Test
	void 운영하는_사람이_적어_둔_값은_그대로_두고_적지_않은_것만_건다() {
		System.setProperty(XmlSafety.PROPERTIES.get(0), "file");

		XmlSafety.apply();
		// 두 번 걸어도 같다.
		XmlSafety.apply();

		assertThat(System.getProperty(XmlSafety.PROPERTIES.get(0))).isEqualTo("file");
		assertThat(System.getProperty(XmlSafety.PROPERTIES.get(1))).isEmpty();
	}

	@Test
	void 설정이_걸린_뒤에는_막는_설정_없이_만든_파서도_밖의_주소를_읽지_않는다() throws Exception {
		AtomicInteger hits = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			hits.incrementAndGet();
			exchange.sendResponseHeaders(404, -1);
			exchange.close();
		});
		server.start();
		try {
			String address = "http://127.0.0.1:" + server.getAddress().getPort() + "/outside";
			String[] documents = {
					// 밖의 DTD.
					"<?xml version=\"1.0\"?><!DOCTYPE x SYSTEM \"" + address + ".dtd\"><x/>",
					// 밖의 개체.
					"<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"" + address + ".txt\">]><x>&e;</x>" };
			// 걸기 전에는 읽는다 (시험이 보는 것이 그 설정임을 확인한다).
			for (String xml : documents) {
				parse(xml);
			}
			assertThat(hits.get()).isPositive();
			hits.set(0);

			XmlSafety.apply();
			for (String xml : documents) {
				parse(xml);
			}

			assertThat(hits.get()).isZero();
		}
		finally {
			server.stop(0);
		}
	}

	/** 문서 파일을 읽는 라이브러리가 하듯, 아무 설정 없이 만든 JDK 의 파서로 읽는다. */
	private static void parse(String xml) {
		try {
			SAXParserFactory.newInstance()
				.newSAXParser()
				.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), new DefaultHandler());
		}
		catch (Exception refused) {
			// 읽기를 거부하거나 밖의 주소가 답하지 않는 것은 여기서 보지 않는다: 밖의 주소에 닿았는지만 본다.
		}
	}

}
