// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Gives a pack's arithmetic the result it has on NVIDIA's OpenGL driver where GLSL leaves it open and Vulkan drivers
 * differ.
 * <ul>
 * <li>{@code clamp(x, low, high)} becomes {@code max(min(x, high), low)}: {@code high} for a NaN, and {@code low} for
 * bounds out of order. OpenGL saturates where {@code high} is 1, so a NaN gives {@code low} there, as it does here.
 * <li>{@code x != x} becomes {@code isnan(x)}, and {@code x == x} its opposite. NVIDIA's Vulkan compiler takes them
 * as never and always true, so a pack's NaN filter would do nothing.
 * </ul>
 */
public final class SpirvGlMaths {
    private static final int MAGIC = 0x07230203;
    private static final int HEADER_WORDS = 5;
    private static final int OP_EXT_INST_IMPORT = 11;
    private static final int OP_EXT_INST = 12;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_COMPOSITE = 44;
    private static final int OP_CONSTANT_NULL = 46;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_COPY_MEMORY = 63;
    private static final int OP_IS_NAN = 156;
    private static final int OP_LOGICAL_NOT = 168;
    private static final int OP_F_ORD_EQUAL = 180;
    private static final int OP_F_UNORD_NOT_EQUAL = 183;
    private static final int OP_LABEL = 248;
    /** GLSL.std.450 FMin, UMin and SMin, then FMax, UMax and SMax, then FClamp, UClamp and SClamp. */
    private static final int FIRST_MIN = 37;
    private static final int FIRST_MAX = 40;
    private static final int FIRST_CLAMP = 43;

    private final int[] words;
    private final IntArrayList out;
    private final Set<Integer> glslStd = new HashSet<>();
    /** The int and float types of 32 bits. */
    private final Set<Integer> scalars = new HashSet<>();
    /** The bits of each constant's components; a null constant has none. */
    private final Map<Integer, int[]> constants = new HashMap<>();
    /** The pointer each value was loaded from, for as long as nothing may have written through one since. */
    private final Map<Integer, Integer> loads = new HashMap<>();
    private int bound;

    private SpirvGlMaths(int[] words) {
        this.words = words;
        this.out = new IntArrayList(words.length + 256);
        this.bound = words[3];
    }

    /** The rewritten module, or {@code spirv} itself when nothing in it needs this. */
    public static ByteBuffer apply(ByteBuffer spirv) {
        ByteBuffer view = spirv.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int[] words = new int[view.remaining() / 4];
        view.asIntBuffer().get(words);
        int[] result = apply(words);
        if (result == words) return spirv;
        ByteBuffer out = ByteBuffer.allocateDirect(result.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        out.asIntBuffer().put(result);
        return out;
    }

    static int[] apply(int[] words) {
        return words.length < HEADER_WORDS || words[0] != MAGIC ? words : new SpirvGlMaths(words).rewritten();
    }

    private int[] rewritten() {
        out.addElements(0, words, 0, HEADER_WORDS);
        boolean changed = false;
        for (int at = HEADER_WORDS; at < words.length; at += words[at] >>> 16) {
            int count = words[at] >>> 16;
            if (count == 0) return words;
            record(at, count);
            int[] replacement = replacement(at);
            changed |= replacement != null;
            if (replacement == null) out.addElements(out.size(), words, at, count);
            else out.addElements(out.size(), replacement);
        }
        if (!changed) return words;
        out.set(3, bound);
        return out.toIntArray();
    }

    /** Notes what the instruction at {@code at} declares or loads; constants come before anything that uses them. */
    private void record(int at, int count) {
        switch (words[at] & 0xFFFF) {
            case OP_EXT_INST_IMPORT -> {
                if (SpirvTrigPrecision.literal(words, at + 2, count - 2).equals("GLSL.std.450")) {
                    glslStd.add(words[at + 1]);
                }
            }
            case OP_TYPE_INT, OP_TYPE_FLOAT -> { if (words[at + 2] == 32) scalars.add(words[at + 1]); }
            case OP_CONSTANT -> {
                if (scalars.contains(words[at + 1])) constants.put(words[at + 2], new int[] {words[at + 3]});
            }
            case OP_CONSTANT_COMPOSITE -> recordVector(at, count - 3);
            case OP_CONSTANT_NULL -> constants.put(words[at + 2], new int[0]);
            case OP_LOAD -> loads.put(words[at + 2], words[at + 3]);
            case OP_STORE, OP_COPY_MEMORY, OP_FUNCTION_CALL, OP_LABEL -> loads.clear();
            default -> { }
        }
    }

    private void recordVector(int at, int size) {
        int[] vector = new int[size];
        for (int index = 0; index < size; index++) {
            int[] part = constants.get(words[at + 3 + index]);
            if (part == null || part.length > 1) return;
            vector[index] = component(part, 0);
        }
        constants.put(words[at + 2], vector);
    }

    private static int component(int[] constant, int index) {
        return index < constant.length ? constant[index] : 0;
    }

    /** The instructions to write in place of the one at {@code at}; null where it stays. */
    private int[] replacement(int at) {
        if (isLooseClamp(at)) return clamp(at);
        return comparesItself(at) ? nanTest(at) : null;
    }

    /** Whether the instruction at {@code at} is a clamp whose result can depend on the order it is taken in. */
    private boolean isLooseClamp(int at) {
        if ((words[at] & 0xFFFF) != OP_EXT_INST || !glslStd.contains(words[at + 3])) return false;
        int kind = words[at + 4] - FIRST_CLAMP;
        if (kind < 0 || kind > 2) return false;
        int[] low = constants.get(words[at + 6]);
        int[] high = constants.get(words[at + 7]);
        if (low == null || high == null) return true;
        for (int index = 0; index < Math.max(low.length, high.length); index++) {
            if (!settled(kind, component(low, index), component(high, index))) return true;
        }
        return false;
    }

    private static boolean settled(int kind, int low, int high) {
        return switch (kind) {
            case 0 -> Float.intBitsToFloat(low) >= 0 && Float.intBitsToFloat(low) <= 1
                    && Float.intBitsToFloat(high) == 1;
            case 1 -> Integer.compareUnsigned(low, high) <= 0;
            default -> low <= high;
        };
    }

    private int[] clamp(int at) {
        int kind = words[at + 4] - FIRST_CLAMP;
        int least = bound++;
        int opcode = 7 << 16 | OP_EXT_INST;
        return new int[] {
                opcode, words[at + 1], least, words[at + 3], FIRST_MIN + kind, words[at + 5], words[at + 7],
                opcode, words[at + 1], words[at + 2], words[at + 3], FIRST_MAX + kind, least, words[at + 6]};
    }

    /** Whether the instruction at {@code at} asks if a float equals itself. */
    private boolean comparesItself(int at) {
        int opcode = words[at] & 0xFFFF;
        if (opcode != OP_F_ORD_EQUAL && opcode != OP_F_UNORD_NOT_EQUAL) return false;
        int left = words[at + 3];
        int right = words[at + 4];
        return left == right || loads.containsKey(left) && loads.get(left).equals(loads.get(right));
    }

    private int[] nanTest(int at) {
        int opcode = 4 << 16 | OP_IS_NAN;
        if ((words[at] & 0xFFFF) == OP_F_UNORD_NOT_EQUAL) {
            return new int[] {opcode, words[at + 1], words[at + 2], words[at + 3]};
        }
        int nan = bound++;
        return new int[] {opcode, words[at + 1], nan, words[at + 3],
                4 << 16 | OP_LOGICAL_NOT, words[at + 1], words[at + 2], nan};
    }
}
