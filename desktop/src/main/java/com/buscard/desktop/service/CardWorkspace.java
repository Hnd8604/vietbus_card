package com.buscard.desktop.service;

import com.buscard.common.CardInfo;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.card.CardSlotManager;

/**
 * Dữ liệu hành khách đã giải mã từ, hoặc chuẩn bị cho, thẻ trong khe. Nó gắn với thẻ đó và bị bỏ
 * mỗi khi có thẻ được cắm hoặc rút, nên không gì có thể bị ghi vào thẻ của người khác.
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

    /** {@code onSlotChange}: cũng bỏ những gì backend đã cấp cho thẻ trước (phiên chủ thẻ). */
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

    /** Ảnh để hiển thị: ảnh đã chọn nhưng chưa lưu, nếu không thì ảnh trên thẻ. */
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
