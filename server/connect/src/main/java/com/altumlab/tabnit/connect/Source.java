package com.altumlab.tabnit.connect;

import java.time.Instant;

/**
 * 등록된 소스 (D5 "소스").
 *
 * @param id 소스의 식별자
 * @param enabled 쓰는가. 소스는 지우지 않는다: 쓰지 않는 것은 거짓으로 둔다
 * @param version 고친 횟수. 고칠 때 요청이 본 값과 다르면 거부한다
 * @param createdAt 등록한 때. 부르는 쪽이 준 값이다
 */
public record Source(String id, SourceDefinition definition, boolean enabled, int version, Instant createdAt) {
}
