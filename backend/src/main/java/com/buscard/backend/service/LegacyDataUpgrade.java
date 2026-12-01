package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.security.Hashes;
import com.buscard.common.RsaKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Fills in data that databases created by earlier versions lack, before the web server accepts requests. Does nothing when complete. */
@Component
public class LegacyDataUpgrade implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(LegacyDataUpgrade.class);

    private final CardRepository cards;
    private final TransactionRepository transactions;
    private final TripService trips;

    public LegacyDataUpgrade(CardRepository cards, TransactionRepository transactions, TripService trips) {
        this.cards = cards;
        this.transactions = transactions;
        this.trips = trips;
    }

    @Override
    @Transactional
    public void afterSingletonsInstantiated() {
        for (CardEntity card : cards.findByPublicKeyHashIsNull()) {
            String hash = Hashes.sha256Hex(RsaKeys.fromBase64(card.getPublicKeyX509()).getEncoded());
            if (cards.existsByPublicKeyHash(hash)) {
                log.warn("The {} trung khoa cong khai voi the khac (phat hanh boi phien ban cu)", card.getCardId());
            } else {
                card.setPublicKeyHash(hash);
                cards.saveAndFlush(card);
            }
        }
        for (String cardId : transactions.findCardIdsWithoutTrips()) {
            cards.findForUpdate(cardId).ifPresent(trips::rebuild);
        }
    }
}
