package com.altumlab.tabnit.pack;

import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * Pack 의 서명을 어떻게 볼지 (D6 9절 "서명", D2 AD-472, AD-490). 설치 설정에서 온다: 읽는 것은 부르는 쪽(api)이 한다.
 *
 * @param trustedKeys 믿는 공개 열쇠 (ECDSA P-256). 어느 하나와 맞으면 서명이 맞는 것이다. 비어 있으면 서명을 검증할 수 없다
 * @param required 서명이 없는 Pack 을 거부하는가
 */
public record PackSignaturePolicy(List<PublicKey> trustedKeys, boolean required) {

    private static final String PEM_BEGIN = "-----BEGIN PUBLIC KEY-----";

    private static final String PEM_END = "-----END PUBLIC KEY-----";

    public PackSignaturePolicy {
        trustedKeys = List.copyOf(Objects.requireNonNull(trustedKeys, "믿는 공개 열쇠의 목록은 반드시 있어야 합니다"));
        for (PublicKey key : trustedKeys) {
            requireP256(key);
        }
        if (required && trustedKeys.isEmpty()) {
            throw new IllegalArgumentException("Pack 의 서명을 요구하는데 서명을 검증할 공개 열쇠가 없습니다. 공개 열쇠를 설치 설정에"
                    + " 적거나, 서명을 요구하지 않게 고치세요.");
        }
    }

    /** 공개 열쇠가 없고 서명을 요구하지 않는다. 서명이 없는 Pack 만 받는다. */
    public static PackSignaturePolicy none() {
        return new PackSignaturePolicy(List.of(), false);
    }

    /**
     * 설치 설정에 적은 글에서 만든다.
     *
     * @param publicKeys 공개 열쇠. PEM (BEGIN PUBLIC KEY 의 묶음. 여럿이면 이어 적는다)이나, 그 안의 base64 만 적은 것
     *        (여럿이면 쉼표로 나눈다). null 이거나 비어 있으면 열쇠가 없는 것이다
     * @param required 서명이 없는 Pack 을 거부하는가
     * @throws IllegalArgumentException 열쇠를 읽지 못했거나, ECDSA P-256 의 열쇠가 아니거나, 열쇠 없이 서명을 요구할 때
     */
    public static PackSignaturePolicy of(String publicKeys, boolean required) {
        List<PublicKey> keys = new ArrayList<>();
        String text = publicKeys == null ? "" : publicKeys.strip();
        if (text.contains("-----")) {
            String rest = text;
            while (!rest.isEmpty()) {
                // 꼬리는 머리의 뒤에서 찾는다: 머리의 끝의 붙임표와 겹쳐 찾지 않는다.
                int end = rest.startsWith(PEM_BEGIN) ? rest.indexOf(PEM_END, PEM_BEGIN.length()) : -1;
                if (end < 0) {
                    throw unreadable(keys.size() + 1, null);
                }
                keys.add(decode(rest.substring(PEM_BEGIN.length(), end), keys.size() + 1));
                rest = rest.substring(end + PEM_END.length()).strip();
            }
        }
        else if (!text.isEmpty()) {
            for (String part : text.split(",", -1)) {
                keys.add(decode(part, keys.size() + 1));
            }
        }
        return new PackSignaturePolicy(keys, required);
    }

    private static PublicKey decode(String base64, int position) {
        String compact = base64.replaceAll("\\s", "");
        if (compact.isEmpty()) {
            throw unreadable(position, null);
        }
        PublicKey key;
        try {
            key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(compact)));
        }
        catch (GeneralSecurityException | IllegalArgumentException e) {
            // 까닭 (base64 가 아니다, EC 의 공개 열쇠가 아니다)을 함께 담는다. 열쇠의 글은 담기지 않는다.
            throw unreadable(position, e);
        }
        requireP256(key);
        return key;
    }

    private static IllegalArgumentException unreadable(int position, Exception cause) {
        // 열쇠의 글은 문구에 담지 않는다.
        return new IllegalArgumentException("Pack 의 서명을 검증할 공개 열쇠 가운데 " + position + "번째를 읽지 못했습니다."
                + " ECDSA P-256 의 공개 열쇠를 PEM (BEGIN PUBLIC KEY)이나 그 안의 base64 로 적으세요. 여럿이면 PEM 은 이어 적고"
                + " base64 는 쉼표로 나눕니다.", cause);
    }

    private static void requireP256(PublicKey key) {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec wanted = parameters.getParameterSpec(ECParameterSpec.class);
            if (key instanceof ECPublicKey ec && ec.getParams().getCurve().equals(wanted.getCurve())
                    && ec.getParams().getGenerator().equals(wanted.getGenerator())
                    && ec.getParams().getOrder().equals(wanted.getOrder())
                    && ec.getParams().getCofactor() == wanted.getCofactor()) {
                return;
            }
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("이 자바에서 ECDSA P-256 을 쓸 수 없습니다.", e);
        }
        throw new IllegalArgumentException("Pack 의 서명을 검증할 공개 열쇠가 ECDSA P-256 의 열쇠가 아닙니다. P-256 (prime256v1)"
                + " 으로 만든 열쇠의 공개 열쇠를 적으세요.");
    }
}
