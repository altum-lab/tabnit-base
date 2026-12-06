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

			@Override
			public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
				if (BackupWebConfiguration.this.backups.restoring()) {
					throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, "RESTORING", null,
							"백업으로 복원하는 중입니다. 끝나면 서버가 다시 뜹니다: 1분쯤 뒤에 다시 로그인하세요.");
				}
				return true;
			}
		}).addPathPatterns("/api/**");
	}

}
