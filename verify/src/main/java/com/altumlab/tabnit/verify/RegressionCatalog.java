package com.altumlab.tabnit.verify;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 회귀 질문으로 물을 수 있는 것의 목록 (D4 3절 "회귀 질문"): 시나리오를 올린 제품에 실제로 있는 개체, 판이 바뀌는 날짜,
 * 판을 올린 단계와 거기서 나온 변동. 모델은 이 가운데에서만 고르고, 고른 것이 여기에 없으면 버린다.
 *
 * <p><b>속성의 값, 관계, 변동의 내용은 담지 않는다</b>: 모델에 보내는 것은 유형의 이름, 입력의 키, 날짜, 단계의 번호,
 * 항목의 키뿐이다.
 *
 * @param entities 개체. 유형 (type)과 키 (key). 제품이 준 차례
 * @param dates 판의 적용일과 그 전날 (yyyy-MM-dd). 날짜의 차례
 * @param steps 판을 올린 단계의 번호. 시나리오의 차례. 올리지 못한 단계는 없다
 * @param changes 변동. 단계의 차례, 그 안에서는 제품이 준 차례
 */
record RegressionCatalog(List<Map<String, Object>> entities, List<String> dates, List<Integer> steps, List<Change> changes) {

    /**
     * 변동 하나를 가리키는 것.
     *
     * @param itemKey 항목의 키: 키 열의 값을 차례대로 적은 목록
     */
    record Change(int step, List<String> itemKey) {
    }

    /**
     * @param steps 시나리오의 단계
     * @param replies 단계마다 판을 올렸을 때의 제품의 답
     * @param entityItems 제품의 개체 찾기가 준 개체 (entityType, entityKey)
     * @throws VerifyMain.NotStarted 유형이나 키가 빈 개체가 있을 때
     */
    static RegressionCatalog of(List<QuestionFile.Step> steps, Map<Integer, Product.Reply> replies, List<Map<?, ?>> entityItems) {
        List<Map<String, Object>> entities = new ArrayList<>();
        for (Map<?, ?> item : entityItems) {
            if (item.get("entityType") == null || item.get("entityKey") == null) {
                // 말없이 빼지 않는다: 목록이 모자란 채로 질문을 만들면 빠진 개체가 드러나지 않는다.
                throw new VerifyMain.NotStarted("개체 찾기의 답에 유형이나 키가 빈 개체가 있습니다. 제품의 답이 계약(D7)과 다릅니다.");
            }
            Map<String, Object> entity = new LinkedHashMap<>();
            entity.put("type", String.valueOf(item.get("entityType")));
            entity.put("key", String.valueOf(item.get("entityKey")));
            entities.add(entity);
        }
        TreeSet<LocalDate> dates = new TreeSet<>();
        List<Integer> uploaded = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        for (QuestionFile.Step step : steps) {
            // 경계의 날짜: 판이 유효해지는 날과 그 전날 (D4 3절 "서로 다른 시점").
            dates.add(step.effectiveDate());
            dates.add(step.effectiveDate().minusDays(1));
            Product.Reply reply = replies.get(step.step());
            if (reply == null || reply.status() != 200 || !(reply.body() instanceof Map<?, ?> body)) {
                continue;
            }
            uploaded.add(step.step());
            if (body.get("changes") instanceof List<?> items) {
                for (Object item : items) {
                    if (item instanceof Map<?, ?> change && change.get("itemKey") != null) {
                        changes.add(new Change(step.step(), RegressionAnswers.split(String.valueOf(change.get("itemKey")))));
                    }
                }
            }
        }
        return new RegressionCatalog(List.copyOf(entities), dates.stream().map(LocalDate::toString).toList(), List.copyOf(uploaded),
                List.copyOf(changes));
    }
}
