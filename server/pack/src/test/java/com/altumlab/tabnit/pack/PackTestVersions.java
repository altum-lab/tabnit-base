package com.altumlab.tabnit.pack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 시험이 고친 Pack 의 버전을 올린다. 내용을 고친 Pack 은 버전을 올려야 다시 적재된다 (D2 AD-458). */
final class PackTestVersions {

    private static final Pattern VERSION = Pattern.compile("tabnit:packVersion \"([0-9]+)\"");

    private PackTestVersions() {
    }

    /** 그 Pack 폴더의 pack.ttl 에 적힌 버전을 하나 올린다. */
    static void bump(Path packDirectory) {
        try {
            Path file = packDirectory.resolve("pack.ttl");
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Matcher found = VERSION.matcher(text);
            if (!found.find()) {
                throw new IllegalStateException("pack.ttl 에 수 하나로 적은 tabnit:packVersion 이 없습니다: " + file);
            }
            Files.writeString(file, text.substring(0, found.start()) + "tabnit:packVersion \""
                    + (Integer.parseInt(found.group(1)) + 1) + "\"" + text.substring(found.end()), StandardCharsets.UTF_8);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
