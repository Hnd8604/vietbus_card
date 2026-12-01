package com.buscard.desktop.ui;

import com.buscard.common.CardInfo;
import com.buscard.desktop.card.CardSlotManager.CardSlotListener;
import com.buscard.desktop.net.AuthRequiredException;
import com.buscard.desktop.service.Errors;
import java.awt.Component;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Runs card and network work off the EDT. Everything touching the card goes through one thread, so operations on a
 * card never interleave.
 */
public final class Async {

    private static final ExecutorService CARD = Executors.newSingleThreadExecutor(daemon("card-io"));
    private static final ExecutorService NET = Executors.newFixedThreadPool(4, daemon("net-io"));
    private static final AtomicInteger RUNNING = new AtomicInteger();

    private static volatile Runnable loginPrompt = () -> { };

    private Async() {
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    /** Invoked on the EDT when work failed because the operator has to log in. */
    public static void setLoginPrompt(Runnable prompt) {
        loginPrompt = prompt;
    }

    public static <T> void card(Component owner, Callable<T> work, Consumer<T> done) {
        run(CARD, owner, work, done, t -> report(owner, t));
    }

    public static <T> void card(Component owner, Callable<T> work, Consumer<T> done, Consumer<Throwable> failed) {
        run(CARD, owner, work, done, failed);
    }

    public static <T> void net(Component owner, Callable<T> work, Consumer<T> done) {
        run(NET, owner, work, done, t -> report(owner, t));
    }

    public static <T> void net(Component owner, Callable<T> work, Consumer<T> done, Consumer<Throwable> failed) {
        run(NET, owner, work, done, failed);
    }

    private static void report(Component owner, Throwable t) {
        if (!(t instanceof AuthRequiredException)) { // the login form tells what is needed
            Dialogs.error(owner, Errors.describe(t));
        }
    }

    private static <T> void run(ExecutorService on, Component owner, Callable<T> work, Consumer<T> done,
                                Consumer<Throwable> failed) {
        RUNNING.incrementAndGet();
        on.execute(() -> {
            T result = null;
            Throwable error = null;
            try {
                result = work.call();
            } catch (Throwable t) {
                error = t;
            }
            T value = result;
            Throwable problem = error;
            SwingUtilities.invokeLater(() -> {
                try {
                    if (problem == null) {
                        done.accept(value);
                    } else {
                        failed.accept(problem);
                        if (problem instanceof AuthRequiredException) {
                            loginPrompt.run();
                        }
                    }
                } finally {
                    RUNNING.decrementAndGet();
                }
            });
        });
    }

    /** True while any work is queued or running (used by the screenshot tool). */
    public static boolean isBusy() {
        return RUNNING.get() > 0;
    }

    /** Delivers card events on the EDT. */
    public static CardSlotListener onEdt(CardSlotListener target) {
        return new CardSlotListener() {
            @Override
            public void onCardInserted(String cardName, CardInfo info) {
                SwingUtilities.invokeLater(() -> target.onCardInserted(cardName, info));
            }

            @Override
            public void onCardEjected() {
                SwingUtilities.invokeLater(target::onCardEjected);
            }

            @Override
            public void onCardUpdated(CardInfo info) {
                SwingUtilities.invokeLater(() -> target.onCardUpdated(info));
            }
        };
    }
}
