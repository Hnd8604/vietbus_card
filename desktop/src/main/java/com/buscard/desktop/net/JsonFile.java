package com.buscard.desktop.net;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.type.TypeFactory;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Một tài liệu JSON trên đĩa. Việc ghi đi vào file tạm rồi được chuyển đè lên file đích, nên khi sập chỉ còn lại
 * nội dung cũ hoặc mới; file không phân tích được sẽ được để sang một bên, không bao giờ bị ghi đè.
 */
final class JsonFile<T> {

    private static final ObjectMapper JSON = BackendClient.newMapper().enable(SerializationFeature.INDENT_OUTPUT);
    /** Tuần tự hóa người dùng trong JVM này; file khóa tuần tự hóa các bản sao ứng dụng khác đang chạy. */
    private static final Object JVM_LOCK = new Object();

    private final Path file;
    private final JavaType type;
    private final Supplier<T> empty;
    private final Consumer<String> warnings;

    JsonFile(Path file, Function<TypeFactory, JavaType> type, Supplier<T> empty, Consumer<String> warnings) {
        this.file = file;
        this.type = type.apply(JSON.getTypeFactory());
        this.empty = empty;
        this.warnings = warnings;
    }

    T read() {
        synchronized (JVM_LOCK) {
            return readUnlocked();
        }
    }

    /** Đọc-sửa-ghi dưới khóa file. */
    void update(Function<T, T> change) {
        synchronized (JVM_LOCK) {
            try {
                Files.createDirectories(file.toAbsolutePath().getParent());
                try (FileChannel ch = FileChannel.open(sibling(".lock"), StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE); FileLock ignored = ch.lock()) {
                    write(change.apply(readUnlocked()));
                }
            } catch (IOException e) {
                throw new LocalStorageException("Không ghi được tệp dữ liệu " + file + ": " + e.getMessage(), e);
            }
        }
    }

    private T readUnlocked() {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            return empty.get();
        } catch (IOException e) {
            throw new LocalStorageException("Không đọc được tệp dữ liệu " + file + ": " + e.getMessage(), e);
        }
        try {
            T value = JSON.readValue(bytes, type);
            return value == null ? empty.get() : value;
        } catch (JsonProcessingException e) {
            setAside();
            return empty.get();
        } catch (IOException e) {
            throw new LocalStorageException("Không đọc được tệp dữ liệu " + file + ": " + e.getMessage(), e);
        }
    }

    private void setAside() {
        Path kept = sibling(".corrupt-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS")));
        try {
            Files.move(file, kept);
        } catch (IOException e) {
            throw new LocalStorageException("Tệp dữ liệu " + file + " bị hỏng và không di chuyển được", e);
        }
        warnings.accept("Tệp dữ liệu bị hỏng đã được giữ lại tại " + kept);
    }

    private void write(T value) throws IOException {
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), file.getFileName().toString(), ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                out.write(JSON.writeValueAsBytes(value));
            }
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ch.force(true);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private Path sibling(String suffix) {
        return file.resolveSibling(file.getFileName() + suffix);
    }
}
