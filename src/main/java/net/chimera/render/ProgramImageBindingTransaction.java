// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.chimera.shaderpack.SelectorNamespace;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Binds a program's images to their selector slots and restores the previous bindings on close. Generic over
 * the slot state, so tests need no Vulkan.
 */
public final class ProgramImageBindingTransaction<S> implements AutoCloseable {
    public interface Store<S> {
        S capture(int slot);
        void bind(int slot, S value);
        void restore(int slot, S value);
        boolean available(S value);
    }

    private final Store<S> store;
    private final int[] slots;
    /** What each of {@link #slots} held, in the same order. */
    private final List<S> previous;
    private boolean closed;

    private ProgramImageBindingTransaction(Store<S> store, int images) {
        this.store = store;
        this.slots = new int[images];
        this.previous = new ArrayList<>(images);
    }

    public static <S> ProgramImageBindingTransaction<S> bind(String program,
            ProgramImageBindingManifest manifest, Store<S> store,
            Function<ProgramImageBindingManifest.Entry, S> resolver) {
        List<ProgramImageBindingManifest.Entry> entries = manifest.entries();
        int images = entries.size();
        for (int i = 0; i < images; i++) {
            if (!SelectorNamespace.isAddressable(entries.get(i).slot())) {
                throw new IllegalArgumentException("SELECTOR_SLOT_UNSUPPORTED:" + entries.get(i).slot());
            }
        }
        ProgramImageBindingTransaction<S> transaction = new ProgramImageBindingTransaction<>(store, images);
        try {
            // capture every slot before resolving, so host aliases see the state before this transaction
            for (int i = 0; i < images; i++) transaction.capture(entries.get(i).slot());
            List<S> resolved = new ArrayList<>(images);
            for (int i = 0; i < images; i++) {
                ProgramImageBindingManifest.Entry entry = entries.get(i);
                S value;
                try {
                    value = resolver.apply(entry);
                    if (!store.available(value)) throw new IllegalStateException("missing resource");
                } catch (RuntimeException failure) {
                    throw new IllegalStateException("RESOURCE_BINDING_UNAVAILABLE:" + program + ":"
                            + entry.symbol() + ":slot=" + entry.slot(), failure);
                }
                resolved.add(value);
            }
            for (int i = 0; i < images; i++) store.bind(entries.get(i).slot(), resolved.get(i));
            return transaction;
        } catch (RuntimeException | Error failure) {
            try { transaction.close(); } catch (RuntimeException | Error rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
    }

    private void capture(int slot) {
        if (containsSlot(slot)) return;
        slots[previous.size()] = slot;
        previous.add(store.capture(slot));
    }

    public boolean containsSlot(int slot) {
        for (int i = 0; i < previous.size(); i++) {
            if (slots[i] == slot) return true;
        }
        return false;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        Throwable failure = null;
        for (int i = 0; i < previous.size(); i++) {
            try { store.restore(slots[i], previous.get(i)); }
            catch (RuntimeException | Error error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
        }
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof Error error) throw error;
    }
}
