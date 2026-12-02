package com.buscard.desktop.service;

import com.buscard.common.CardInfo;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.card.CardSlotManager;

/**
 * Passenger data decrypted from, or prepared for, the card in the slot. It is bound to that card and is dropped
 * whenever a card is inserted or removed, so nothing can be written to another person's card.
 */
public class CardWorkspace implements CardSlotManager.CardSlotListener {

    private String cardId;
    private PassengerProfile profile;
    private byte[] photo;
    private byte[] pendingPhoto;
    private final Runnable onSlotChange;

    public CardWorkspace() {
        this(() -> { });
    }

    /** {@code onSlotChange}: also drop what the backend granted for the previous card (cardholder session). */
    public CardWorkspace(Runnable onSlotChange) {
        this.onSlotChange = onSlotChange;
    }

    public synchronized void open(String cardId, PassengerProfile profile, byte[] photo) {
        this.cardId = cardId;
        this.profile = profile;
        this.photo = photo;
        this.pendingPhoto = null;
    }

    public synchronized boolean isOpen() {
        return cardId != null;
    }

    public synchronized boolean isOpenFor(String id) {
        return cardId != null && cardId.equals(id);
    }

    public synchronized PassengerProfile profile() {
        return profile;
    }

    /** Photo to show: the one chosen but not saved yet, else the one on the card. */
    public synchronized byte[] photo() {
        return pendingPhoto != null ? pendingPhoto : photo;
    }

    public synchronized byte[] pendingPhoto() {
        return pendingPhoto;
    }

    public synchronized void choosePhoto(byte[] jpeg) {
        if (cardId == null) {
            throw new ServiceException("Nhập PIN mở hồ sơ của thẻ trước khi chọn ảnh");
        }
        pendingPhoto = jpeg;
    }

    public synchronized void clear() {
        cardId = null;
        profile = null;
        photo = null;
        pendingPhoto = null;
    }

    @Override
    public void onCardInserted(String cardName, CardInfo info) {
        clear();
        onSlotChange.run();
    }

    @Override
    public void onCardEjected() {
        clear();
        onSlotChange.run();
    }

    @Override
    public void onCardUpdated(CardInfo info) {
        if (!isOpenFor(info.cardId())) {
            clear();
        }
    }
}
