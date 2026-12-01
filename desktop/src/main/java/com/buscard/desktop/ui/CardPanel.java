package com.buscard.desktop.ui;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardInfo;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.card.CardSlotManager.CardSlotListener;
import com.buscard.desktop.service.ServiceException;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JPanel;

/** Screen that works with the inserted card. Subclasses get card events on the EDT through {@link #cardChanged}. */
abstract class CardPanel extends JPanel implements CardSlotListener {

    protected final AppContext app;
    /** Last known public data of the inserted card; null without a card. */
    protected CardInfo card;

    CardPanel(AppContext app) {
        this.app = app;
        app.slots.addListener(Async.onEdt(this));
    }

    /** {@code newCard}: another card than before (inserted or removed). */
    protected abstract void cardChanged(boolean newCard);

    /** Runs {@code work} with the inserted card off the EDT and refreshes every panel afterwards. */
    protected <T> void withCard(Function<BusCardClient, T> work, Consumer<T> done) {
        Async.card(this, () -> callCard(work), done);
    }

    protected <T> T callCard(Function<BusCardClient, T> work) {
        BusCardClient client = app.slots.getClient();
        if (client == null) {
            throw new ServiceException("Vui lòng cắm thẻ vào khe trước");
        }
        try {
            return work.apply(client);
        } finally {
            app.slots.refreshCardInfo();
        }
    }

    @Override
    public void onCardInserted(String cardName, CardInfo info) {
        card = info;
        cardChanged(true);
    }

    @Override
    public void onCardEjected() {
        card = null;
        cardChanged(true);
    }

    @Override
    public void onCardUpdated(CardInfo info) {
        card = info;
        cardChanged(false);
    }
}
