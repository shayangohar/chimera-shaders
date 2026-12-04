// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;

import java.nio.ByteBuffer;
import java.util.List;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memGetAddress;

/**
 * An NGX parameter map. It is a C++ object, so each Set and Get overload is called through its vtable slot;
 * which slot holds which overload depends on the compiler that built the driver.
 */
final class NgxParameters {
    /** The vtable slots of the overloads Chimera calls. */
    record Layout(String name, int setPointer, int setInt, int setUnsigned, int setFloat, int setWord,
            int getPointer, int getInt, int getUnsigned, int getFloat, int getWord) {}

    // declared as Set(ull, float, double, uint, int, d3d11, d3d12, void*), the same Gets, then Reset;
    // MSVC groups a name's overloads and reverses them, Itanium keeps declaration order
    static final Layout MSVC = new Layout("MSVC", 0, 3, 4, 6, 7, 8, 11, 12, 14, 15);
    static final Layout ITANIUM = new Layout("Itanium", 7, 4, 3, 1, 0, 15, 12, 11, 9, 8);

    private final long object;
    private final Layout layout;

    NgxParameters(long object, Layout layout) {
        if (object == NULL) throw new IllegalArgumentException("no parameter map");
        this.object = object;
        this.layout = layout;
    }

    long address() {
        return object;
    }

    /** The layouts to try, the platform's compiler first. */
    static List<Layout> candidates() {
        return Platform.get() == Platform.WINDOWS ? List.of(MSVC, ITANIUM) : List.of(ITANIUM, MSVC);
    }

    void setPointer(String name, long value) {
        set(layout.setPointer(), NgxCore.PARAMETER_SET_WORD, name, value);
    }

    void setInt(String name, int value) {
        set(layout.setInt(), NgxCore.PARAMETER_SET_INT, name, value);
    }

    void setUnsigned(String name, int value) {
        set(layout.setUnsigned(), NgxCore.PARAMETER_SET_INT, name, value);
    }

    void setFloat(String name, float value) {
        set(layout.setFloat(), NgxCore.PARAMETER_SET_FLOAT, name, value);
    }

    void setWord(String name, long value) {
        set(layout.setWord(), NgxCore.PARAMETER_SET_WORD, name, value);
    }

    /** The pointer under {@code name}, or 0 when the map has none. */
    long getPointer(String name) {
        Long raw = get(layout.getPointer(), name);
        return raw == null ? NULL : raw;
    }

    /** The int under {@code name}, or {@code fallback} when the map has none. */
    int getInt(String name, int fallback) {
        Long raw = get(layout.getInt(), name);
        return raw == null ? fallback : raw.intValue();
    }

    int getUnsigned(String name, int fallback) {
        Long raw = get(layout.getUnsigned(), name);
        return raw == null ? fallback : raw.intValue();
    }

    float getFloat(String name, float fallback) {
        Long raw = get(layout.getFloat(), name);
        return raw == null ? fallback : Float.intBitsToFloat(raw.intValue());
    }

    long getWord(String name, long fallback) {
        Long raw = get(layout.getWord(), name);
        return raw == null ? fallback : raw;
    }

    private void set(int slot, NativeCall call, String name, Object value) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            call.call(method(slot), object, memAddress(stack.UTF8(name)), value);
        }
    }

    /** The eight bytes a Get wrote, low bytes first, or null when it failed. */
    private Long get(int slot, String name) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer out = stack.calloc(8, 8);
            int result = NgxCore.PARAMETER_GET.call(method(slot), object, memAddress(stack.UTF8(name)),
                    memAddress(out));
            return NgxCore.succeeded(result) ? out.getLong(0) : null;
        }
    }

    private long method(int slot) {
        return memGetAddress(memGetAddress(object) + (long) slot * Long.BYTES);
    }

    /**
     * Whether typed values round-trip through a fresh map under {@code layout}. Every overload but the floats
     * passes its value in an integer register, so a wrong guess stores garbage rather than crashing, and the
     * float check catches it.
     */
    static boolean roundTrips(NgxCore core, Layout layout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer out = stack.callocPointer(1);
            if (!NgxCore.succeeded(core.allocateParameters(memAddress(out)))) return false;
            NgxParameters map = new NgxParameters(out.get(0), layout);
            try {
                map.setFloat("Chimera.Probe.Float", 0.625f);
                map.setInt("Chimera.Probe.Int", -12345);
                map.setUnsigned("Chimera.Probe.Unsigned", 0xC0FFEE);
                map.setWord("Chimera.Probe.Word", 0x123456789ABCDEF0L);
                return map.getFloat("Chimera.Probe.Float", 0) == 0.625f
                        && map.getInt("Chimera.Probe.Int", 0) == -12345
                        && map.getUnsigned("Chimera.Probe.Unsigned", 0) == 0xC0FFEE
                        && map.getWord("Chimera.Probe.Word", 0) == 0x123456789ABCDEF0L;
            } finally {
                core.destroyParameters(out.get(0));
            }
        }
    }
}
