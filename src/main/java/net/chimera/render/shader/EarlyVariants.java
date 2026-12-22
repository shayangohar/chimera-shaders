// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.google.common.util.concurrent.Uninterruptibles;
import net.chimera.ChimeraMod;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * Pipeline variants created on worker threads before a draw needs them. Only the creation itself runs there; every
 * method is the render thread's.
 */
final class EarlyVariants<K> {
    /** Two halve the wait for a large pack and leave the game's own threads room. */
    private static final int WORKERS = 2;

    private final ToLongFunction<K> create;
    private final Map<K, FutureTask<Long>> requested = new HashMap<>();
    private ExecutorService workers;

    EarlyVariants(ToLongFunction<K> create) {
        this.create = create;
    }

    /** How many are requested and not taken. */
    int outstanding() {
        return requested.size();
    }

    /** Queues {@code key}'s variant, once. */
    void request(K key) {
        if (requested.containsKey(key)) return;
        FutureTask<Long> creation = new FutureTask<>(() -> create.applyAsLong(key));
        requested.put(key, creation);
        if (workers == null) workers = Executors.newFixedThreadPool(WORKERS, EarlyVariants::worker);
        workers.execute(creation);
    }

    /** Whether {@code key}'s variant can be taken without waiting; the first call requests it. */
    boolean ready(K key) {
        request(key);
        return requested.get(key).isDone();
    }

    /**
     * Hands over {@code key}'s variant, creating it here if no worker has begun and waiting if one has. Null when it
     * was never requested or failed, which leaves the creation and its error to the caller.
     */
    Long take(K key) {
        FutureTask<Long> creation = requested.remove(key);
        if (creation == null) return null;
        creation.run();
        try {
            return Uninterruptibles.getUninterruptibly(creation);
        } catch (ExecutionException failure) {
            ChimeraMod.LOGGER.debug("[chimera] early pipeline variant failed", failure.getCause());
            return null;
        }
    }

    /** Ends the workers after what they have begun. {@code keep} takes each variant they made; the rest are dropped. */
    void stop(Consumer<K> keep) {
        if (workers == null) return;
        workers.shutdownNow();
        workers.close();
        workers = null;
        requested.values().removeIf(creation -> creation.state() != Future.State.SUCCESS);
        List.copyOf(requested.keySet()).forEach(keep);
        requested.clear();
    }

    private static Thread worker(Runnable work) {
        Thread thread = new Thread(work, "Chimera pipeline worker");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    }
}
