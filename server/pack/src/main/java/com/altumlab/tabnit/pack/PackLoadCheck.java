package com.altumlab.tabnit.pack;

import java.util.List;

/**
 * Pack 폴더를 적재하면 어떻게 될지를 저장하지 않고 본 것 (D6 9절 "적재의 승인", D2 AD-498). 적재의 요청에 쓴다.
 *
 * @param outcome 지금 적재하면 처음 적재인가 ({@code LOADED}), 고친 것으로 바꾸는가 ({@code UPDATED}), 같아서 그대로인가
 *        ({@code UNCHANGED})
 * @param packVersion 폴더의 Pack 의 버전
 * @param previousVersion 지금 적재되어 있는 버전. 적재된 적이 없으면 null
 * @param changeCount 적재하면 바뀔 것의 줄 수
 * @param fingerprint 본 때의 폴더의 지문. 소문자 16진 64자
 * @param signatureVerified 서명한 Pack 이고 서명이 맞았는가
 * @param rollbackToSeq 되돌리기를 본 것이면 어느 적재로 되돌리려는가 (D2 AD-540). 그때 지문은 보관한 묶음의 해시다.
 *        폴더의 적재를 본 것이면 null
 * @param unmaskedAttributes 그렇게 하면 가릴 속성의 표시가 꺼지는 속성의 이름 (지금 적재된 것에서는 가릴 속성인데 새 정의에서는
 *        아니다). 글자 코드 순. 없으면 비어 있다. 부르는 쪽이 가린 값 보기 권한을 보는 데 쓴다 (D2 AD-586)
 */
public record PackLoadCheck(String packId, PackLoadResult.Outcome outcome, String packVersion, String previousVersion,
        int changeCount, String fingerprint, List<PackWarning> warnings, boolean signatureVerified, Integer rollbackToSeq,
        List<String> unmaskedAttributes) {

    public PackLoadCheck {
        warnings = List.copyOf(warnings);
        unmaskedAttributes = List.copyOf(unmaskedAttributes);
    }

    /** 되돌리기를 본 것. */
    public PackLoadCheck(String packId, PackLoadResult.Outcome outcome, String packVersion, String previousVersion,
            int changeCount, String fingerprint, List<PackWarning> warnings, boolean signatureVerified, Integer rollbackToSeq) {
        this(packId, outcome, packVersion, previousVersion, changeCount, fingerprint, warnings, signatureVerified, rollbackToSeq,
                List.of());
    }

    /** 지금 적재된 정의와 새 정의를 견줘, 가릴 속성의 표시가 꺼지는 속성을 담은 것. 적재된 것이 없으면 (stored 가 null) 없다. */
    PackLoadCheck unmasking(PackDefinition stored, PackDefinition next) {
        return new PackLoadCheck(packId, outcome, packVersion, previousVersion, changeCount, fingerprint, warnings, signatureVerified,
                rollbackToSeq, unmasked(stored, next));
    }

    /** 앞의 정의에서는 가릴 속성인데 뒤의 정의에서는 아닌 속성. 글자 코드 순. */
    public static List<String> unmasked(PackDefinition stored, PackDefinition next) {
        if (stored == null) {
            return List.of();
        }
        java.util.SortedSet<String> still = next.sensitiveAttributes();
        return stored.sensitiveAttributes().stream().filter(name -> !still.contains(name)).toList();
    }

    /** 폴더의 적재를 본 것. */
    public PackLoadCheck(String packId, PackLoadResult.Outcome outcome, String packVersion, String previousVersion,
            int changeCount, String fingerprint, List<PackWarning> warnings, boolean signatureVerified) {
        this(packId, outcome, packVersion, previousVersion, changeCount, fingerprint, warnings, signatureVerified, null);
    }
}
