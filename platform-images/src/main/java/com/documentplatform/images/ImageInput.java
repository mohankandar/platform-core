package com.documentplatform.images;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * One image file to convert: a file, a stream or bytes. Its name and declared type are never used; the format is
 * told from its first bytes. A stream is read once, up to the byte limit, and not closed (the app owns it).
 */
public final class ImageInput {

    private final Path path;
    private final InputStream stream;
    private final byte[] bytes;

    private ImageInput(Path path, InputStream stream, byte[] bytes) {
        this.path = path;
        this.stream = stream;
        this.bytes = bytes;
    }

    public static ImageInput of(Path file) {
        return new ImageInput(Objects.requireNonNull(file, "file"), null, null);
    }

    public static ImageInput of(InputStream stream) {
        return new ImageInput(null, Objects.requireNonNull(stream, "stream"), null);
    }

    /** The bytes are not copied; do not change them during the conversion. */
    public static ImageInput of(byte[] bytes) {
        return new ImageInput(null, null, Objects.requireNonNull(bytes, "bytes"));
    }

    /** The whole input, or null when it is longer than {@code max} bytes. */
    byte[] read(long max) throws IOException {
        if (bytes != null) return bytes.length > max ? null : bytes;
        if (path != null) {
            if (Files.size(path) > max) return null;
            try (InputStream in = Files.newInputStream(path)) {
                return bounded(in, max);
            }
        }
        return bounded(stream, max);
    }

    private static byte[] bounded(InputStream in, long max) throws IOException {
        byte[] b = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
        return b.length > max ? null : b;
    }

    static InputStream stream(byte[] b) {
        return new ByteArrayInputStream(b);
    }
}
