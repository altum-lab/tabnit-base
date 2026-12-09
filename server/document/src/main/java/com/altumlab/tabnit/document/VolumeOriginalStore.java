package com.altumlab.tabnit.document;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 서버 볼륨의 원문 보관 (D2 AD-594). 폴더 하나 아래에 열쇠대로 파일을 둔다.
 *
 * <p>열쇠는 정한 꼴만 받는다 (폴더를 벗어나는 글자가 없다). 곁에 다 쓴 뒤 이름을 바꿔 준다: 쓰다 끊긴 파일이 원문으로
 * 남지 않는다. 링크를 따라가지 않는다.
 */
public final class VolumeOriginalStore implements OriginalStore {

    /** 열쇠의 꼴: 소문자와 숫자의 마디를 빗금으로 이은 것. 점이 없다 (위의 폴더로 가지 못한다). */
    private static final Pattern KEY = Pattern.compile("[a-z0-9]{1,64}(/[a-z0-9]{1,64}){0,3}");

    private final Path root;

    /**
     * @param root 원문을 둘 폴더. 없으면 만든다
     */
    public VolumeOriginalStore(Path root) {
        this.root = Objects.requireNonNull(root, "원문을 둘 폴더는 반드시 있어야 합니다").toAbsolutePath().normalize();
    }

    @Override
    public String kind() {
        return "VOLUME";
    }

    @Override
    public void put(String key, byte[] content) {
        Path file = path(key);
        Path partial = file.resolveSibling(file.getFileName() + ".part");
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new FileAlreadyExistsException(file.toString());
            }
            Files.deleteIfExists(partial);
            Files.write(partial, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (IOException e) {
            try {
                Files.deleteIfExists(partial);
            }
            catch (IOException again) {
                e.addSuppressed(again);
            }
            throw new OriginalStoreException("원문을 서버의 폴더에 두지 못했습니다. 폴더의 권한과 디스크의 빈 곳을 확인하세요.", e);
        }
    }

    @Override
    public Optional<byte[]> get(String key) {
        Path file = path(key);
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(file));
        }
        catch (NoSuchFileException e) {
            return Optional.empty();
        }
        catch (IOException e) {
            throw new OriginalStoreException("원문을 서버의 폴더에서 읽지 못했습니다. 폴더의 권한을 확인하세요.", e);
        }
    }

    @Override
    public boolean exists(String key) {
        return Files.isRegularFile(path(key), LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public void remove(String key) {
        try {
            Files.deleteIfExists(path(key));
        }
        catch (IOException e) {
            throw new OriginalStoreException("원문을 서버의 폴더에서 치우지 못했습니다. 폴더의 권한을 확인하세요.", e);
        }
    }

    /**
     * 이 폴더의 원문을 묶음 하나로 적는다 (화면의 백업. D2 AD-615). 설치 스크립트가 만드는 묶음과 서로 읽힌다.
     *
     * @return 담은 원문의 수
     */
    public int archiveTo(java.io.OutputStream out) throws IOException {
        return OriginalsArchive.write(this.root, out);
    }

    /** 묶음의 원문을 이 폴더에 푼다 (화면의 복원). 이미 있는 원문은 건드리지 않는다. 지우는 일은 없다. */
    public OriginalsArchive.Extracted restoreFrom(java.io.InputStream in) throws IOException {
        return OriginalsArchive.extract(in, this.root);
    }

    private Path path(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("원문의 열쇠의 꼴이 틀렸습니다: 소문자와 숫자의 마디를 빗금으로 이은 것이어야 합니다");
        }
        Path file = this.root.resolve(key).normalize();
        if (!file.startsWith(this.root)) {
            throw new IllegalArgumentException("원문의 열쇠가 원문의 폴더를 벗어납니다");
        }
        return file;
    }
}
