package com.altumlab.tabnit.document;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 원문 폴더를 묶음 (tar) 하나로 적고, 묶음을 원문 폴더에 푼다 (D2 AD-606, AD-615). 화면의 백업과 복원이 쓴다. 설치
 * 스크립트 ({@code install.sh backup})가 {@code tar} 로 만드는 묶음과 서로 읽힌다: 어느 쪽으로 뜬 것이든 어느 쪽으로든 푼다.
 * 라이브러리 없이 ustar 의 꼴을 직접 쓰고 읽는다.
 *
 * <p><b>묶음을 믿지 않는다</b>: 푸는 것은 원문의 열쇠의 꼴 (소문자와 숫자의 마디를 빗금으로 이은 것)인 보통 파일뿐이다.
 * 다른 곳을 가리키는 것 (링크)이나 장치 따위가 들어 있으면 아무것도 풀지 않는다. 이미 있는 파일은 건드리지 않는다 (원문은
 * 내용의 지문으로 이름이 정해져 있어 같은 이름이면 같은 내용이다). 지우는 일은 없다.
 */
public final class OriginalsArchive {

    private static final int BLOCK = 512;

    /** 원문의 열쇠의 꼴. {@link VolumeOriginalStore} 의 것과 같다. */
    private static final Pattern KEY = Pattern.compile("[a-z0-9]{1,64}(/[a-z0-9]{1,64}){0,3}");

    private OriginalsArchive() {
    }

    /**
     * 푼 결과.
     *
     * @param extracted 새로 푼 파일의 수
     * @param present 이미 있어 건드리지 않은 파일의 수
     * @param ignored 원문의 열쇠의 꼴이 아니어서 풀지 않은 보통 파일의 수 (하다 만 파일 따위)
     */
    public record Extracted(int extracted, int present, int ignored) {
    }

    /** 묶음이 읽을 수 없는 꼴이거나 풀어서는 안 되는 것이 들어 있다. 아무것도 풀지 않았다. */
    public static final class InvalidArchiveException extends IOException {

        private static final long serialVersionUID = 1L;

        InvalidArchiveException(String message) {
            super(message);
        }
    }

    /**
     * 원문 폴더의 원문을 묶음으로 적는다. 순서는 열쇠의 글자 코드 순이다. 원문의 열쇠의 꼴이 아닌 파일 (하다 만 파일)과 링크는
     * 담지 않는다. 폴더가 없으면 빈 묶음이다.
     *
     * @return 담은 파일의 수
     */
    public static int write(Path root, OutputStream out) throws IOException {
        List<String> keys = new ArrayList<>();
        if (Files.isDirectory(root)) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    String key = root.relativize(file).toString().replace('\\', '/');
                    if (KEY.matcher(key).matches() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        keys.add(key);
                    }
                }
            }
        }
        keys.sort(null);
        for (String key : keys) {
            Path file = root.resolve(key);
            long size = Files.size(file);
            // 이름은 설치 스크립트의 묶음과 같이 ./ 로 시작한다.
            out.write(header("./" + key, size, Files.getLastModifiedTime(file).toMillis() / 1000));
            long copied;
            try (InputStream in = Files.newInputStream(file)) {
                copied = in.transferTo(out);
            }
            if (copied != size) {
                throw new IOException("묶는 동안 원문 파일의 크기가 달라졌습니다: " + key);
            }
            out.write(new byte[(int) ((BLOCK - size % BLOCK) % BLOCK)]);
        }
        // 끝: 빈 덩이 둘.
        out.write(new byte[BLOCK * 2]);
        out.flush();
        return keys.size();
    }

    private static byte[] header(String name, long size, long modifiedSeconds) throws IOException {
        byte[] block = new byte[BLOCK];
        // 이름이 100 자를 넘으면 앞머리 (ustar 의 prefix, 155 자까지)와 이름으로 빗금에서 나눠 적는다.
        String prefix = "";
        String last = name;
        if (name.length() > 100) {
            int cut = -1;
            for (int i = name.indexOf('/'); i >= 0; i = name.indexOf('/', i + 1)) {
                if (i <= 155 && name.length() - i - 1 <= 100) {
                    cut = i;
                    break;
                }
            }
            if (cut < 0) {
                throw new IOException("원문의 열쇠가 묶음에 적기에는 너무 깁니다: " + name);
            }
            prefix = name.substring(0, cut);
            last = name.substring(cut + 1);
        }
        if (size >= 8L * 1024 * 1024 * 1024) {
            throw new IOException("원문 파일이 묶음에 적기에는 너무 큽니다 (8 GiB 이상): " + name);
        }
        byte[] nameBytes = last.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(nameBytes, 0, block, 0, nameBytes.length);
        byte[] prefixBytes = prefix.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(prefixBytes, 0, block, 345, prefixBytes.length);
        octal(block, 100, 8, 0640);
        octal(block, 108, 8, 0);
        octal(block, 116, 8, 0);
        octal(block, 124, 12, size);
        octal(block, 136, 12, Math.max(0, modifiedSeconds));
        java.util.Arrays.fill(block, 148, 156, (byte) ' ');
        block[156] = '0';
        byte[] magic = "ustar\u000000".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, block, 257, magic.length);
        long sum = 0;
        for (byte value : block) {
            sum += value & 0xff;
        }
        byte[] check = String.format("%06o", sum).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(check, 0, block, 148, 6);
        block[154] = 0;
        block[155] = ' ';
        return block;
    }

    private static void octal(byte[] block, int offset, int length, long value) {
        byte[] digits = String.format("%0" + (length - 1) + "o", value).getBytes(StandardCharsets.US_ASCII);
        if (digits.length != length - 1) {
            throw new IllegalArgumentException("묶음의 머리에 적지 못하는 큰 값입니다");
        }
        System.arraycopy(digits, 0, block, offset, digits.length);
        block[offset + length - 1] = 0;
    }

    /**
     * 묶음을 본 결과.
     *
     * @param originals 원문의 열쇠의 꼴인 보통 파일의 수 (풀 것)
     * @param others 그 꼴이 아닌 보통 파일의 수 (풀지 않는 것: 하다 만 파일 따위. 설치 스크립트는 이것도 원문의 수에 센다)
     */
    public record Checked(int originals, int others) {

        /** 묶음에 든 보통 파일 모두의 수. 설치 스크립트가 요약에 적는 수와 같다. */
        public int files() {
            return this.originals + this.others;
        }
    }

    /**
     * 묶음에 든 보통 파일의 수를 세고 꼴을 본다. 아무것도 쓰지 않는다. 풀기 전에 부른다: 풀어서는 안 되는 것이 들어 있으면
     * 여기서 걸린다.
     *
     * @throws InvalidArchiveException 묶음을 읽을 수 없거나 링크 따위가 들어 있을 때
     */
    public static Checked check(InputStream in) throws IOException {
        Extracted read = read(in, null);
        return new Checked(read.extracted() + read.present(), read.ignored());
    }

    /**
     * 묶음을 원문 폴더에 푼다. 이미 있는 파일은 건드리지 않는다. 먼저 {@link #check} 로 본 묶음이어야 한다 (도중에 틀린 것을
     * 만나면 그 앞의 파일은 이미 풀려 있다: 풀린 것은 원문의 꼴의 파일뿐이고 지워지는 것은 없다).
     */
    public static Extracted extract(InputStream in, Path root) throws IOException {
        Files.createDirectories(root);
        return read(in, root.toAbsolutePath().normalize());
    }

    private static Extracted read(InputStream in, Path root) throws IOException {
        int extracted = 0;
        int present = 0;
        int ignored = 0;
        // 한 묶음 안에서 같은 이름이 파일이면서 폴더일 수 없다 (ab 와 ab/cd): 풀다가 걸리면 쓰레기가 남는다. 미리 본다.
        java.util.Set<String> fileKeys = new java.util.HashSet<>();
        java.util.Set<String> folders = new java.util.HashSet<>();
        byte[] block = new byte[BLOCK];
        while (true) {
            if (!fill(in, block)) {
                throw new InvalidArchiveException("묶음이 끝의 표시 없이 끝났습니다 (잘린 파일입니다).");
            }
            if (blank(block)) {
                // 끝의 표시. 뒤의 것은 읽지 않는다.
                return new Extracted(extracted, present, ignored);
            }
            verifyChecksum(block);
            long size = size(block);
            char type = block[156] == 0 ? '0' : (char) (block[156] & 0xff);
            String name = name(block);
            switch (type) {
                case '5' -> {
                    // 폴더: 풀 때 필요한 폴더는 스스로 만든다. 내용이 없다.
                    skip(in, padded(size));
                }
                case 'x', 'g' -> {
                    // 덧붙인 머리 (pax): 읽지 않고 넘긴다. 이름은 머리의 것만 쓰고 아래에서 꼴을 본다.
                    skip(in, padded(size));
                }
                case '0', '7' -> {
                    String key = name.startsWith("./") ? name.substring(2) : name;
                    if (!KEY.matcher(key).matches()) {
                        ignored++;
                        skip(in, padded(size));
                        break;
                    }
                    if (folders.contains(key)) {
                        throw new InvalidArchiveException("묶음에 같은 이름이 파일이면서 폴더로 들어 있습니다. 풀지 않습니다.");
                    }
                    for (int cut = key.indexOf('/'); cut >= 0; cut = key.indexOf('/', cut + 1)) {
                        if (fileKeys.contains(key.substring(0, cut))) {
                            throw new InvalidArchiveException("묶음에 같은 이름이 파일이면서 폴더로 들어 있습니다. 풀지 않습니다.");
                        }
                        folders.add(key.substring(0, cut));
                    }
                    fileKeys.add(key);
                    if (root == null) {
                        extracted++;
                        skip(in, padded(size));
                    }
                    else if (write(in, root, key, size)) {
                        extracted++;
                    }
                    else {
                        present++;
                    }
                }
                case 'L', 'K', 'S' -> throw new InvalidArchiveException("묶음에 이 제품이 읽지 못하는 꼴 (아주 긴 이름이나 듬성한 파일의"
                        + " 덧붙임)이 들어 있습니다. 풀지 않습니다.");
                default -> throw new InvalidArchiveException("묶음에 보통 파일과 폴더가 아닌 것 (링크나 장치 따위)이 들어 있습니다. 풀지"
                        + " 않습니다.");
            }
        }
    }

    /** 그 열쇠의 파일을 쓴다. 이미 있으면 쓰지 않고 내용을 넘긴다. */
    private static boolean write(InputStream in, Path root, String key, long size) throws IOException {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root)) {
            throw new InvalidArchiveException("묶음의 파일이 원문의 폴더를 벗어납니다.");
        }
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            skip(in, padded(size));
            return false;
        }
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new InvalidArchiveException("원문의 자리에 파일이 아닌 것 (폴더나 링크)이 있습니다. 풀지 않습니다.");
        }
        Files.createDirectories(file.getParent());
        // 원문 폴더 안의 폴더가 다른 곳을 가리키는 것 (링크)이면 쓰지 않는다: 밖에 쓰이지 않게 한다.
        if (!file.getParent().toRealPath().startsWith(root.toRealPath())) {
            throw new InvalidArchiveException("원문의 폴더 안에 다른 곳을 가리키는 폴더가 있습니다. 풀지 않습니다.");
        }
        Path partial = file.resolveSibling(file.getFileName() + ".part");
        Files.deleteIfExists(partial);
        try {
            try (OutputStream out = Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[64 * 1024];
                long left = size;
                while (left > 0) {
                    int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                    if (read < 0) {
                        throw new InvalidArchiveException("묶음이 파일의 가운데에서 끝났습니다 (잘린 파일입니다).");
                    }
                    out.write(buffer, 0, read);
                    left -= read;
                }
            }
            skip(in, padded(size) - size);
            Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
            return true;
        }
        finally {
            Files.deleteIfExists(partial);
        }
    }

    private static boolean fill(InputStream in, byte[] block) throws IOException {
        int filled = in.readNBytes(block, 0, block.length);
        if (filled == 0) {
            return false;
        }
        if (filled != block.length) {
            throw new InvalidArchiveException("묶음의 덩이가 모자랍니다 (잘린 파일입니다).");
        }
        return true;
    }

    private static boolean blank(byte[] block) {
        for (byte value : block) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }

    private static void verifyChecksum(byte[] block) throws InvalidArchiveException {
        long sum = 0;
        for (int i = 0; i < block.length; i++) {
            sum += i >= 148 && i < 156 ? ' ' : block[i] & 0xff;
        }
        if (sum != number(block, 148, 8)) {
            throw new InvalidArchiveException("묶음의 머리가 상했습니다 (지문이 맞지 않습니다).");
        }
    }

    private static long size(byte[] block) throws InvalidArchiveException {
        if ((block[124] & 0x80) != 0) {
            throw new InvalidArchiveException("묶음에 너무 큰 파일이 들어 있습니다.");
        }
        return number(block, 124, 12);
    }

    /** 8진수의 글자로 적힌 수. 빈칸과 NUL 로 끝난다. */
    private static long number(byte[] block, int offset, int length) throws InvalidArchiveException {
        long value = 0;
        boolean digits = false;
        for (int i = offset; i < offset + length; i++) {
            int c = block[i] & 0xff;
            if (c == 0 || c == ' ') {
                if (digits) {
                    break;
                }
                continue;
            }
            if (c < '0' || c > '7') {
                throw new InvalidArchiveException("묶음의 머리의 수를 읽지 못했습니다.");
            }
            value = value * 8 + (c - '0');
            digits = true;
        }
        return value;
    }

    /** 머리의 이름. ustar 의 앞머리 (prefix)가 있으면 붙인다. */
    private static String name(byte[] block) {
        String name = text(block, 0, 100);
        boolean ustar = text(block, 257, 5).equals("ustar");
        String prefix = ustar ? text(block, 345, 155) : "";
        return prefix.isEmpty() ? name : prefix + "/" + name;
    }

    private static String text(byte[] block, int offset, int length) {
        int end = offset;
        while (end < offset + length && block[end] != 0) {
            end++;
        }
        return new String(block, offset, end - offset, StandardCharsets.ISO_8859_1);
    }

    private static long padded(long size) {
        return size + (BLOCK - size % BLOCK) % BLOCK;
    }

    private static void skip(InputStream in, long count) throws IOException {
        try {
            in.skipNBytes(count);
        }
        catch (EOFException e) {
            throw new InvalidArchiveException("묶음이 파일의 가운데에서 끝났습니다 (잘린 파일입니다).");
        }
    }
}
