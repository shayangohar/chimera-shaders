// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gives a pack's arithmetic the result it has on NVIDIA's OpenGL driver where GLSL leaves it open and Vulkan drivers
 * differ.
 * <ul>
 * <li>{@code clamp(x, low, high)} becomes {@code max(min(x, high), low)}: {@code low} for bounds out of order and, on
 * NVIDIA, {@code high} for a NaN. A clamp to 1 stays, and so does a component from 0 to 1 beside others, as OpenGL
 * saturates those: a NaN gives {@code low}.
 * <li>{@code x != x} becomes {@code isnan(x)}, and {@code x == x} its opposite. NVIDIA's Vulkan compiler takes them
 * as never and always true, so a pack's NaN filter would do nothing.
 * <li>A constant zero divisor becomes the smallest normal number, and a constant infinity in a sum or a product the
 * largest finite one. NVIDIA's Vulkan compiler can take such a result as undefined, and then hands back whatever a
 * register held.
 * </ul>
 */
public final class SpirvGlMaths {
    private static final int MAGIC = 0x07230203;
    private static final int HEADER_WORDS = 5;
    private static final int OP_EXT_INST_IMPORT = 11;
    private static final int OP_EXT_INST = 12;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_COMPOSITE = 44;
    private static final int OP_CONSTANT_NULL = 46;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_COPY_MEMORY = 63;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_VECTOR_SHUFFLE = 79;
    private static final int OP_COMPOSITE_CONSTRUCT = 80;
    private static final int OP_F_ADD = 129;
    private static final int OP_F_SUB = 131;
    private static final int OP_F_MUL = 133;
    private static final int OP_F_DIV = 136;
    private static final int OP_VECTOR_TIMES_SCALAR = 142;
    private static final int OP_IS_NAN = 156;
    private static final int OP_CONTROL_BARRIER = 224;
    private static final int OP_MEMORY_BARRIER = 225;
    private static final int FIRST_ATOMIC = 227;
    private static final int LAST_ATOMIC = 242;
    private static final int OP_LOGICAL_NOT = 168;
    private static final int OP_F_ORD_EQUAL = 180;
    private static final int OP_F_UNORD_NOT_EQUAL = 183;
    private static final int OP_LABEL = 248;
    /** GLSL.std.450 FMin, UMin and SMin, then FMax, UMax and SMax, then FClamp, UClamp and SClamp. */
    private static final int FIRST_MIN = 37;
    private static final int FIRST_MAX = 40;
    private static final int FIRST_CLAMP = 43;
    private static final int FMA = 50;
    /** A positive infinity's bits, which are the exponent's. */
    private static final int INFINITY = 0x7F800000;
    private static final int ONE = 0x3F800000;
    private static final int SMALLEST_NORMAL = 0x00800000;
    private static final int LARGEST_FINITE = 0x7F7FFFFF;

    /** A constant's type, that of its components, and the id and bits of each; a null constant's have no id. */
    private record Constant(int type, int component, int[] ids, int[] bits) {}

    private final int[] words;
    private final IntArrayList out;
    private final Set<Integer> glslStd = new HashSet<>();
    private final Set<Integer> floats = new HashSet<>();
    private final Set<Integer> halves = new HashSet<>();
    private final Set<Integer> ints = new HashSet<>();
    /** Each vector type's component type and size. */
    private final Map<Integer, int[]> vectors = new HashMap<>();
    /** The constants of 32-bit numbers, and of 16-bit floats with the bits they have as 32-bit ones. */
    private final Map<Integer, Constant> constants = new HashMap<>();
    /** The variable and indices each access chain points at. */
    private final Map<Integer, List<Integer>> chains = new HashMap<>();
    /** What each value was loaded from, for as long as nothing may have written through a pointer since. */
    private final Map<Integer, List<Integer>> loads = new HashMap<>();
    /** The constants made here, by type and content, and their declarations. */
    private final Map<List<Integer>, Integer> made = new HashMap<>();
    private final IntArrayList declarations = new IntArrayList();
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
        int functions = 0;
        for (int at = HEADER_WORDS; at < words.length; at += words[at] >>> 16) {
            int count = words[at] >>> 16;
            if (count == 0) return words;
            if (functions == 0 && (words[at] & 0xFFFF) == OP_FUNCTION) functions = out.size();
            record(at, count);
            int[] replacement = replacement(at);
            changed |= replacement != null;
            if (replacement == null) out.addElements(out.size(), words, at, count);
            else out.addElements(out.size(), replacement);
        }
        if (!changed) return words;
        out.addAll(functions, declarations);
        out.set(3, bound);
        return out.toIntArray();
    }

    /** Notes what the instruction at {@code at} declares or loads; constants come before anything that uses them. */
    private void record(int at, int count) {
        int opcode = words[at] & 0xFFFF;
        switch (opcode) {
            case OP_EXT_INST_IMPORT -> {
                if (SpirvTrigPrecision.literal(words, at + 2, count - 2).equals("GLSL.std.450")) {
                    glslStd.add(words[at + 1]);
                }
            }
            case OP_TYPE_INT, OP_TYPE_FLOAT -> {
                if (words[at + 2] == 32) (opcode == OP_TYPE_FLOAT ? floats : ints).add(words[at + 1]);
                else if (words[at + 2] == 16 && opcode == OP_TYPE_FLOAT) halves.add(words[at + 1]);
            }
            case OP_TYPE_VECTOR -> vectors.put(words[at + 1], new int[] {words[at + 2], words[at + 3]});
            // unoptimised, as compute stages are, a literal vector is put together where it is used
            case OP_CONSTANT, OP_CONSTANT_COMPOSITE, OP_CONSTANT_NULL, OP_COMPOSITE_CONSTRUCT ->
                    recordConstant(opcode, at);
            case OP_ACCESS_CHAIN -> chains.put(words[at + 2],
                    IntArrayList.wrap(Arrays.copyOfRange(words, at + 3, at + count)));
            case OP_LOAD -> loads.put(words[at + 2],
                    chains.getOrDefault(words[at + 3], IntArrayList.of(words[at + 3])));
            case OP_STORE, OP_COPY_MEMORY, OP_FUNCTION_CALL, OP_LABEL, OP_CONTROL_BARRIER, OP_MEMORY_BARRIER ->
                    loads.clear();
            default -> {
                if (opcode >= FIRST_ATOMIC && opcode <= LAST_ATOMIC) loads.clear();
            }
        }
    }

    private void recordConstant(int opcode, int at) {
        int[] vector = vectors.getOrDefault(words[at + 1], new int[] {words[at + 1], 1});
        boolean half = halves.contains(vector[0]);
        if (!half && !floats.contains(vector[0]) && !ints.contains(vector[0])) return;
        int[] ids = new int[vector[1]];
        int[] bits = new int[vector[1]];
        boolean composite = opcode == OP_CONSTANT_COMPOSITE || opcode == OP_COMPOSITE_CONSTRUCT;
        // a vector can be put together from smaller ones
        if (composite && (words[at] >>> 16) - 3 != ids.length) return;
        if (opcode == OP_CONSTANT) {
            ids[0] = words[at + 2];
            bits[0] = half ? Float.floatToRawIntBits(Float.float16ToFloat((short) words[at + 3])) : words[at + 3];
        }
        for (int index = 0; composite && index < ids.length; index++) {
            Constant part = constants.get(words[at + 3 + index]);
            if (part == null) return;
            ids[index] = words[at + 3 + index];
            bits[index] = part.bits()[0];
        }
        constants.put(words[at + 2], new Constant(words[at + 1], vector[0], ids, bits));
    }

    /** The instructions to write in place of the one at {@code at}; null where it stays. */
    private int[] replacement(int at) {
        if (isClamp(at)) return clamp(at);
        return comparesItself(at) ? nanTest(at) : finite(at);
    }

    private boolean isClamp(int at) {
        return (words[at] & 0xFFFF) == OP_EXT_INST && glslStd.contains(words[at + 3])
                && words[at + 4] >= FIRST_CLAMP && words[at + 4] <= FIRST_CLAMP + 2;
    }

    /** Whether the order a component is clamped in is OpenGL's already, or makes no difference. */
    private static boolean settled(int kind, int low, int high) {
        return switch (kind) {
            case 0 -> Float.intBitsToFloat(low) >= 0 && high == ONE;
            case 1 -> Integer.compareUnsigned(low, high) <= 0;
            default -> low <= high;
        };
    }

    private int[] clamp(int at) {
        int kind = words[at + 4] - FIRST_CLAMP;
        Constant low = constants.get(words[at + 6]);
        Constant high = constants.get(words[at + 7]);
        if (low == null || high == null) return ordered(at, words[at + 2]);
        int size = low.bits().length;
        int[] picked = new int[size];
        int settled = 0;
        int kept = 0;
        for (int index = 0; index < size; index++) {
            if (settled(kind, low.bits()[index], high.bits()[index])) settled++;
            // beside other bounds OpenGL saturates from 0 alone
            boolean keep = kind == 0 && low.bits()[index] == 0 && high.bits()[index] == ONE;
            picked[index] = keep ? size + index : index;
            if (keep) kept++;
        }
        if (settled == size) return null;
        if (kept == 0) return ordered(at, words[at + 2]);
        // each component from one clamp or the other
        int most = bound++;
        IntArrayList mixed = IntArrayList.wrap(ordered(at, most));
        int own = mixed.size();
        mixed.addElements(own, words, at, 8);
        mixed.set(own + 2, bound++);
        mixed.addAll(IntArrayList.of((5 + size) << 16 | OP_VECTOR_SHUFFLE, words[at + 1], words[at + 2], most,
                mixed.getInt(own + 2)));
        mixed.addElements(mixed.size(), picked);
        return mixed.toIntArray();
    }

    /** The clamp at {@code at} as a min and then a max, whose id is {@code result}. */
    private int[] ordered(int at, int result) {
        int kind = words[at + 4] - FIRST_CLAMP;
        int least = bound++;
        int opcode = 7 << 16 | OP_EXT_INST;
        return new int[] {
                opcode, words[at + 1], least, words[at + 3], FIRST_MIN + kind, words[at + 5], words[at + 7],
                opcode, words[at + 1], result, words[at + 3], FIRST_MAX + kind, least, words[at + 6]};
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

    /** The sum, product or quotient at {@code at} with finite constants; null where it has those already. */
    private int[] finite(int at) {
        int opcode = words[at] & 0xFFFF;
        int first = switch (opcode) {
            case OP_F_ADD, OP_F_SUB, OP_F_MUL, OP_F_DIV, OP_VECTOR_TIMES_SCALAR -> 3;
            case OP_EXT_INST -> glslStd.contains(words[at + 3]) && words[at + 4] == FMA ? 5 : 0;
            default -> 0;
        };
        if (first == 0) return null;
        int[] instruction = Arrays.copyOfRange(words, at, at + (words[at] >>> 16));
        boolean changed = false;
        for (int index = first; index < instruction.length; index++) {
            int id = instruction[index];
            instruction[index] = finite(id, opcode == OP_F_DIV && index == 4);
            changed |= instruction[index] != id;
        }
        return changed ? instruction : null;
    }

    /** The constant to use for {@code id}: itself, unless a component is infinite, or zero in a divisor. */
    private int finite(int id, boolean divisor) {
        Constant constant = constants.get(id);
        if (constant == null || !floats.contains(constant.component())) return id;
        int[] ids = constant.ids().clone();
        boolean changed = false;
        for (int index = 0; index < ids.length; index++) {
            int bits = constant.bits()[index];
            int magnitude = bits & Integer.MAX_VALUE;
            // GPUs flush a denormal to zero
            boolean zero = divisor && magnitude < SMALLEST_NORMAL;
            if (!zero && magnitude != INFINITY) continue;
            ids[index] = declare(OP_CONSTANT, constant.component(),
                    bits & Integer.MIN_VALUE | (zero ? SMALLEST_NORMAL : LARGEST_FINITE));
            changed = true;
        }
        if (!changed) return id;
        return ids.length == 1 ? ids[0] : declare(OP_CONSTANT_COMPOSITE, constant.type(), ids);
    }

    private int declare(int opcode, int type, int... operands) {
        IntArrayList content = IntArrayList.of(opcode, type);
        content.addElements(2, operands);
        return made.computeIfAbsent(content, key -> {
            int id = bound++;
            declarations.addAll(IntArrayList.of((3 + operands.length) << 16 | opcode, type, id));
            declarations.addElements(declarations.size(), operands);
            return id;
        });
    }
}
