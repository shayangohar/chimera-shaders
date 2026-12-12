// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's BaseInstancer and InstancedInstancer, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceWriter;
import dev.engine_room.flywheel.api.instance.Instancer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.chimera.shaderpack.PackEntityIdResolver;
import org.lwjgl.system.MemoryUtil;

/** One model's instances, packed for the GPU. Any thread may add, change or remove them; the render thread packs. */
final class PackedInstancer<I extends Instance> implements Instancer<I>, Handle.State<I> {
    final InstancerKey<I> key;
    final Instancers owner;
    /** Bytes from one packed instance to the next: the layout's size in whole uints. */
    final int stride;
    /** One draw per mesh of the model. */
    final List<InstancedDraw> draws = new ArrayList<>();
    private final InstanceWriter<I> writer;
    private final Object lock = new Object();
    // the four below are guarded by lock
    private final ArrayList<I> instances = new ArrayList<>();
    private final ArrayList<Handle<I>> handles = new ArrayList<>();
    private final BitSet changed = new BitSet();
    private final BitSet removed = new BitSet();
    /** Where the packed data starts in the instance buffer every instancer shares, in uints. */
    int base = -1;
    private long data;
    private int capacity;
    private int packedCount;
    private long packedAt;
    /** How many leading instances hold last frame's pose in data; any after them are new. */
    private int matched;
    /** The instances with a pose last frame, and the uint their old data starts at in the shared buffer. */
    int previousCount;
    int previousBase;
    /** Whether pack overwrote some of last frame's poses, so they were saved to {@link #previous} first. */
    private boolean saved;
    private long previous;
    private int previousCapacity;
    private Object idsVersion;
    private int visualId;

    PackedInstancer(InstancerKey<I> key, Instancers owner) {
        this.key = key;
        this.owner = owner;
        this.stride = (key.type().layout().byteSize() + 3) & ~3;
        this.writer = key.type().writer();
    }

    @Override
    public I createInstance() {
        Handle<I> handle = new Handle<>(this);
        I instance = key.type().create(handle);
        synchronized (lock) {
            add(instance, handle);
        }
        return instance;
    }

    @Override
    public void stealInstance(I instance) {
        if (instance == null || !(instance.handle() instanceof Handle<?> held)) return;
        @SuppressWarnings("unchecked")
        Handle<I> handle = (Handle<I>) held;
        Handle.State<I> state = handle.state;
        if (state == this) return;
        if (state instanceof PackedInstancer<I> other) {
            other.remove(handle.index);
            handle.state = this;
            synchronized (lock) {
                add(instance, handle);
            }
        } else if (state instanceof Handle.Hidden<I> hidden && !hidden.returnsTo(this)) {
            handle.state = new Handle.Hidden<>(key, owner, instance);
        }
    }

    /** Takes back an instance that was hidden. */
    Handle.State<I> reveal(Handle<I> handle, I instance) {
        synchronized (lock) {
            add(instance, handle);
        }
        return this;
    }

    @Override
    public Handle.State<I> setChanged(int index) {
        synchronized (lock) {
            if (holds(index)) changed.set(index);
        }
        return this;
    }

    @Override
    public Handle.State<I> setDeleted(int index) {
        remove(index);
        return Handle.Deleted.state();
    }

    @Override
    public Handle.State<I> setVisible(Handle<I> handle, int index, boolean visible) {
        if (visible) return this;
        synchronized (lock) {
            if (!holds(index)) return this;
            removed.set(index);
            return new Handle.Hidden<>(key, owner, instances.get(index));
        }
    }

    int instanceCount() {
        synchronized (lock) {
            return instances.size();
        }
    }

    /** Closes the gaps removed instances left; runs between the visuals' updates and the draw. */
    void compact() {
        synchronized (lock) {
            if (removed.isEmpty()) return;
            int before = instances.size();
            int after = before - removed.cardinality();
            if (after == 0) {
                clear();
                return;
            }
            int write = removed.nextSetBit(0);
            int kept = Math.min(write, matched);
            // everything from the first gap on moves
            if (write < after) changed.set(write, after);
            changed.clear(after, before);
            for (int scan = write; scan < before && write < after; scan++, write++) {
                scan = removed.nextClearBit(scan);
                if (scan == write) continue;
                if (scan < matched) {
                    // follow the same handle through compaction before pack overwrites its old pose
                    MemoryUtil.memCopy(data + (long) scan * stride, data + (long) write * stride, stride);
                    kept++;
                }
                Handle<I> handle = handles.get(scan);
                handles.set(write, handle);
                instances.set(write, instances.get(scan));
                handle.index = write;
            }
            removed.clear();
            matched = kept;
            instances.subList(after, before).clear();
            handles.subList(after, before).clear();
        }
    }

    /** Packs the instances that changed since the last call, in frame {@code frame}. */
    void pack(long frame) {
        synchronized (lock) {
            int count = instances.size();
            previousCount = owner.motion() ? matched : 0;
            matched = owner.motion() ? count : 0;
            // instances added after the old poses leave them in place
            int first = changed.nextSetBit(0);
            saved = first >= 0 && first < previousCount;
            if (saved) savePrevious();
            packedCount = count;
            if (changed.isEmpty()) return;
            if (count > capacity) grow(count);
            for (int at = changed.nextSetBit(0); at >= 0 && at < count; at = changed.nextSetBit(at + 1)) {
                writer.write(data + (long) at * stride, instances.get(at));
            }
            changed.clear();
        }
        packedAt = frame;
    }

    /** Copies last frame's poses before pack overwrites them. */
    private void savePrevious() {
        if (previousCount > previousCapacity) {
            previousCapacity = capacity;
            previous = MemoryUtil.nmemReallocChecked(previous, (long) capacity * stride);
        }
        MemoryUtil.memCopy(data, previous, (long) previousCount * stride);
    }

    /**
     * Reserves room at {@code start} for saved poses and returns the next free uint. Unsaved poses are read in
     * place: a spinning part reads the same data at both frame times.
     */
    int layOutPrevious(int start) {
        previousBase = saved ? start : base;
        return saved ? start + previousCount * (stride / Integer.BYTES) : start;
    }

    void copyPrevious(SlotData.Buffer buffer) {
        if (saved) buffer.put(previous, (long) previousBase * Integer.BYTES, (long) previousCount * stride);
    }

    /** The visual's unsigned 16-bit id as FamilyVertexWriter writes it. Resolve once per pack on the render thread. */
    int visualId() {
        VisualOwner visual = key.visual();
        if (visual.entityName() != null) {
            PackEntityIdResolver ids = owner.entities.get();
            if (ids != idsVersion) {
                visualId = ids.resolveName(visual.entityName()) & 0xFFFF;
                idsVersion = ids;
            }
        } else if (visual.block() != BakedBlocks.NONE) {
            Object version = owner.blocks.version();
            if (version != idsVersion) {
                visualId = owner.blocks.id(visual.block()) & 0xFFFF;
                idsVersion = version;
            }
        }
        return visualId;
    }

    /** The packed instances, {@link #stride} apart; moves when the instancer grows. */
    long data() {
        return data;
    }

    /** How many instances the packed data held when it was last brought up to date; what a frame draws. */
    int packedCount() {
        return packedCount;
    }

    /** The frame that last changed the packed data. */
    long packedAt() {
        return packedAt;
    }

    /** The uints the instancer has room for; its span of the shared instance buffer. */
    int capacityWords() {
        return capacity * (stride / 4);
    }

    /** Forgets every instance but keeps the memory; their handles go dead. */
    void clear() {
        synchronized (lock) {
            for (Handle<I> handle : handles) {
                // a stolen handle belongs to its new instancer
                if (handle.state != this) continue;
                handle.index = -1;
                handle.state = Handle.Deleted.state();
            }
            instances.clear();
            matched = 0;
            handles.clear();
            changed.clear();
            removed.clear();
        }
    }

    void delete() {
        MemoryUtil.nmemFree(previous);
        previous = 0;
        previousCapacity = 0;
        MemoryUtil.nmemFree(data);
        data = 0;
        capacity = 0;
        for (InstancedDraw draw : draws) draw.delete(owner.meshes);
        draws.clear();
    }

    private void add(I instance, Handle<I> handle) {
        handle.index = instances.size();
        instances.add(instance);
        handles.add(handle);
        changed.set(handle.index);
    }

    private void remove(int index) {
        synchronized (lock) {
            if (holds(index)) removed.set(index);
        }
    }

    private boolean holds(int index) {
        return index >= 0 && index < instances.size();
    }

    private void grow(int count) {
        int room = Math.max(count, capacity + Math.max(16, capacity * 3 / 5));
        long bytes = (long) room * stride;
        long held = (long) capacity * stride;
        data = MemoryUtil.nmemReallocChecked(data, bytes);
        // the bytes a layout leaves between instances stay zero
        MemoryUtil.memSet(data + held, 0, bytes - held);
        capacity = room;
    }
}
