package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardInfo;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.net.BackendClient;

/** Passenger profile and photo, on the card (encrypted) and at the backend. */
public class ProfileService {

    /** Backend copy of everything that belongs in the encrypted area of a card. */
    record Snapshot(PassengerProfile profile, byte[] photo) {
    }

    private final BackendClient backend;
    private final CardWorkspace workspace;

    public ProfileService(BackendClient backend, CardWorkspace workspace) {
        this.backend = backend;
        this.workspace = workspace;
    }

    public CardWorkspace workspace() {
        return workspace;
    }

    /** Verifies the PIN and loads the decrypted profile and photo into the workspace. */
    public void unlock(BusCardClient client, String pin) {
        workspace.clear();
        client.verifyPin(Inputs.pin(pin));
        reload(client);
    }

    /** Reads the card again; the PIN must already be verified in this session. */
    public void reload(BusCardClient client) {
        CardInfo info = client.getInfo();
        workspace.open(info.cardId(), client.readProfile(), client.readPhoto(info.photoLength()));
    }

    /** Saves edited data and the chosen photo, at the backend first (it validates), then on the card. */
    public void save(BusCardClient client, PassengerProfile edited) {
        CardInfo info = requireOpen(client);
        if (edited.category() != info.category()) {
            throw new ServiceException("Đối tượng ưu tiên chỉ được đổi bởi quản trị viên");
        }
        Card card = backend.card(info.cardId());
        if (card == null) {
            throw new ServiceException("Thẻ chưa được đăng ký trên hệ thống");
        }
        byte[] photo = workspace.pendingPhoto();
        if (card.passengerId() != null) {
            // The record's own category is kept: it may be ahead of the chip after an admin change.
            backend.updatePassenger(card.passengerId(), edited.fullName(), edited.dateOfBirth(), edited.phone(),
                    backend.passenger(card.passengerId()).category());
            if (photo != null) {
                backend.putPhoto(card.passengerId(), photo);
            }
        }
        write(client, new Snapshot(edited, photo));
        reload(client);
    }

    /** Verifies the PIN, then rewrites profile and photo from the passenger record. */
    public void restore(BusCardClient client, String pin, long passengerId) {
        Snapshot snapshot = snapshot(passengerId);
        client.verifyPin(Inputs.pin(pin));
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

    private CardInfo requireOpen(BusCardClient client) {
        CardInfo info = client.getInfo();
        if (!workspace.isOpenFor(info.cardId())) {
            workspace.clear();
            throw new ServiceException("Hồ sơ đang mở không thuộc thẻ này, vui lòng nhập lại PIN");
        }
        return info;
    }
}
