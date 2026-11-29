package com.altumlab.tabnit.pack;

/**
 * 담당자 배정 표의 한 줄 (D6 "assignments.ttl", D2 AD-450): 역할과 범위 값에 담당자를 짝짓는다.
 *
 * @param role 역할. 규칙이 적는 이름과 글자 그대로 같아야 걸린다
 * @param scopeValue 범위 값. 조치의 대상에서 규칙이 정한 속성으로 읽은 값과 글자 그대로 견준다. null 이면 그 역할의
 *        "그 밖"의 줄이다: 값이 맞는 줄이 없을 때 쓴다
 * @param assignee 담당자. 사용자의 아이디다. 그 아이디의 사용자가 있는지는 여기서 보지 않는다
 */
public record AssignmentDefinition(String role, String scopeValue, String assignee) {
}
