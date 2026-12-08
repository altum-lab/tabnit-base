package com.altumlab.tabnit.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 복원하는 동안 다른 API 요청을 받지 않는다 (카드 E-36, D2 AD-564): 그 동안 쓴 것은 바꿔 끼울 때 사라지고, 끼우는 순간에는
 * 저장소에 붙지 못한다. 503 RESTORING 으로 알린다. 복원을 청한 요청 자신은 이미 지나갔다.
 */
@Configuration(proxyBeanMethods = false)
class BackupWebConfiguration implements WebMvcConfigurer {

	private final BackupService backups;

	BackupWebConfiguration(BackupService backups) {
		this.backups = backups;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(new HandlerInterceptor() {

			private static final String ENTERED = "tabnit.activity.entered";

			@Override
			public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
				// 돌고 있는 요청으로 센다: 복원은 끼우기 전에 이 수가 0 이 되기를 기다린다 (D2 AD-589). 복원하는 중이면
				// 세지 않고 거부한다.
				if (!BackupWebConfiguration.this.backups.activity().tryEnter()) {
					throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, "RESTORING", null,
							"백업으로 복원하는 중입니다. 끝나면 서버가 다시 뜹니다: 1분쯤 뒤에 다시 로그인하세요.");
				}
				request.setAttribute(ENTERED, Boolean.TRUE);
				return true;
			}

			@Override
			public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
				if (request.getAttribute(ENTERED) != null) {
					request.removeAttribute(ENTERED);
					BackupWebConfiguration.this.backups.activity().leave();
				}
			}
		}).addPathPatterns("/api/**");
	}

}
