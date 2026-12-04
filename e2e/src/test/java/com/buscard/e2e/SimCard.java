package com.buscard.e2e;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardInfo;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.card.CardSlotManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Một thẻ vật lý (mô phỏng): ảnh JCardSim lưu bền chứa {@code BusCardApplet}, lưu trong thư mục khe
 * riêng. Chuyển thẻ sang một máy là cắm lại thẻ ở đó, việc này bắt đầu phiên thẻ mới (chưa xác minh PIN)
 * và xóa hồ sơ đang mở của máy đó, đúng như rút thẻ thật khỏi một đầu đọc và cắm vào đầu đọc khác.
 */
final class SimCard {

    private final Path cardsDir;
    private final String slot;
    private CardSlotManager reader;

    SimCard(Path cardsDir, String slot) {
        this.cardsDir = cardsDir;
        this.slot = slot;
    }

    /** Cắm thẻ vào đầu đọc của {@code machine}; trả về client APDU của phiên mới. */
    BusCardClient insertInto(AppContext machine) {
        eject();
        reader = new CardSlotManager(cardsDir);
        reader.addListener(machine.workspace);
        reader.insertSavedSimulatedCard(slot);
        return reader.getClient();
    }

    BusCardClient client() {
        if (reader == null || reader.getClient() == null) {
            throw new IllegalStateException("card " + slot + " is not inserted");
        }
        return reader.getClient();
    }

    CardInfo info() {
        return client().getInfo();
    }

    void eject() {
        if (reader != null) {
            reader.eject();
            reader = null;
        }
    }

    /** Chép ảnh chip đã lưu đúng như hiện tại (bản dump mà kẻ tấn công có thể khôi phục sau này). */
    SimCard copyImageAs(String newSlot) {
        Path from = cardsDir.resolve(slot);
        Path to = cardsDir.resolve(newSlot);
        try (Stream<Path> files = Files.walk(from)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new SimCard(cardsDir, newSlot);
    }
}
