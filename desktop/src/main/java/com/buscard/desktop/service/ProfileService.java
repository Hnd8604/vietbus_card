package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardInfo;
import com.buscard.common.CardStatusException;
import com.buscard.common.PassengerProfile;
import java.util.Arrays;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.net.BackendClient;

/** Hồ sơ và ảnh hành khách, trên thẻ (mã hóa) và ở backend. */
public class ProfileService {

    /** Bản sao ở backend của mọi thứ thuộc vùng mã hóa trên thẻ. */
    record Snapshot(PassengerProfile profile, byte[] photo) {
    }

    private final BackendClient backend;
    private final CardWorkspace workspace;
    private final CardVerifier verifier;

    public ProfileService(BackendClient backend, CardWorkspace workspace, CardVerifier verifier) {
        this.verifier = verifier;
        this.backend = backend;
        this.workspace = workspace;
    }

    public CardWorkspace workspace() {
        return workspace;
    }

    /** Xác minh PIN và tải hồ sơ cùng ảnh đã giải mã vào workspace. */
    public void unlock(BusCardClient client, String pin) {
        workspace.clear();
        verifier.verifyPin(client, pin);
        reload(client);
    }

    /** Đọc lại thẻ; PIN phải đã được xác minh trong phiên này. */
    public void reload(BusCardClient client) {
        CardInfo info = client.getInfo();
        workspace.open(info.cardId(), client.readProfile(), client.readPhoto(info.photoLength()));
    }

    /** Lưu dữ liệu đã sửa và ảnh đã chọn, ở backend trước (backend kiểm tra hợp lệ), rồi trên thẻ. */
    public void save(BusCardClient client, PassengerProfile edited) {
        CardInfo info = requireOpen(client);
        if (edited.category() != info.category()) {
            throw new ServiceException("Đối tượng ưu tiên chỉ được đổi bởi quản trị viên");
        }
        verifier.ensureHolderSession(client, info.cardId()); // KIOSK chỉ thấy hành khách bên trong phiên đó
        Card card = backend.card(info.cardId());
        if (card == null) {
            throw new ServiceException("Thẻ chưa được đăng ký trên hệ thống");
        }
        byte[] photo = workspace.pendingPhoto();
        if (card.passengerId() != null) {
            // Giữ đối tượng của chính bản ghi: nó có thể đi trước chip sau khi admin thay đổi.
            backend.updatePassenger(card.passengerId(), edited.fullName(), edited.dateOfBirth(), edited.phone(),
                    backend.passenger(card.passengerId()).category());
            if (photo != null) {
                backend.putPhoto(card.passengerId(), photo);
            }
        }
        write(client, new Snapshot(edited, photo));
        reload(client);
    }

    /** Xác minh PIN, rồi ghi lại hồ sơ và ảnh từ bản ghi hành khách. */
    public void restore(BusCardClient client, String pin, long passengerId) {
        Snapshot snapshot = snapshot(passengerId);
        verifier.verifyPin(client, pin);
        write(client, snapshot);
        reload(client);
    }

    Snapshot snapshot(long passengerId) {
        Passenger p = backend.passenger(passengerId);
        return new Snapshot(new PassengerProfile(p.fullName(), p.dateOfBirth(), p.phone(), p.category()),
                p.hasPhoto() ? backend.photo(passengerId) : null);
    }

    void write(BusCardClient client, Snapshot snapshot) {
        client.updateProfile(snapshot.profile());
        if (snapshot.photo() != null) {
            client.writePhoto(snapshot.photo());
        }
    }

    /** Chỉ ghi những gì còn thiếu hoặc khác trên thẻ (lần ghi ảnh có thể đã bị cắt ngang). */
    boolean complete(BusCardClient client, Snapshot snapshot) {
        boolean changed = false;
        if (!snapshot.profile().equals(client.readProfile())) {
            client.updateProfile(snapshot.profile());
            changed = true;
        }
        if (snapshot.photo() != null && !Arrays.equals(snapshot.photo(), readPhoto(client))) {
            client.writePhoto(snapshot.photo());
            changed = true;
        }
        return changed;
    }

    private static byte[] readPhoto(BusCardClient client) {
        try {
            return client.readPhoto(client.getInfo().photoLength());
        } catch (CardStatusException | IllegalArgumentException e) {
            return null; // không đọc được thì tính là thiếu
        }
    }

    private CardInfo requireOpen(BusCardClient client) {
        CardInfo info = client.getInfo();
        if (!workspace.isOpenFor(info.cardId())) {
            workspace.clear();
            throw new ServiceException("Hồ sơ đang mở không thuộc thẻ này, vui lòng nhập lại PIN");
        }
        return info;
    }
}
