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
 */
public record PackLoadCheck(String packId, PackLoadResult.Outcome outcome, String packVersion, String previousVersion,
        int changeCount, String fingerprint, List<PackWarning> warnings, boolean signatureVerified, Integer rollbackToSeq) {

    public PackLoadCheck {
        warnings = List.copyOf(warnings);
    }

    /** 폴더의 적재를 본 것. */
    public PackLoadCheck(String packId, PackLoadResult.Outcome outcome, String packVersion, String previousVersion,
            int changeCount, String fingerprint, List<PackWarning> warnings, boolean signatureVerified) {
        this(packId, outcome, packVersion, previousVersion, changeCount, fingerprint, warnings, signatureVerified, null);
    }
}
