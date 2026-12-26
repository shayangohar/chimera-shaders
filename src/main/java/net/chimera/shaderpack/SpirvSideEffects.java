// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** What a module does that depends on how often it runs, or beside which invocations: writes, atomics, subgroups. */
final class SpirvSideEffects {
    private static final int MAGIC = 0x07230203;
    private static final int HEADER_WORDS = 5;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_FUNCTION_PARAMETER = 55;
    private static final int OP_VARIABLE = 59;
    private static final int OP_STORE = 62;
    private static final int OP_COPY_MEMORY = 63;
    private static final int OP_COPY_MEMORY_SIZED = 64;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_IN_BOUNDS_ACCESS_CHAIN = 66;
    private static final int OP_IMAGE_WRITE = 99;
    private static final int OP_ATOMIC_LOAD = 227;
    private static final int OP_ATOMIC_XOR = 242;
    /** OpAtomicFMinEXT, OpAtomicFMaxEXT and OpAtomicFAddEXT. */
    private static final Set<Integer> FLOAT_ATOMICS = Set.of(5614, 5615, 6035);
    /** The GroupNonUniform capabilities, QuadControlKHR, SubgroupBallotKHR and SubgroupVoteKHR. */
    private static final Set<Integer> SUBGROUPS =
            Set.of(61, 62, 63, 64, 65, 66, 67, 68, 4423, 4431, 5087, 5297, 6026);
    /** Output, Workgroup, Private and Function. */
    private static final Set<Integer> OWN_STORAGE = Set.of(3, 4, 6, 7);

    /** Each pointer type's storage class, and the pointers seen so far into an invocation's or a group's own memory. */
    private final Map<Integer, Integer> pointerTypes = new HashMap<>();
    private final Set<Integer> own = new HashSet<>();

    private SpirvSideEffects() {}

    /** The first side effect of {@code spirv}, as in "writes memory", or null without one. */
    static String of(byte[] spirv) {
        int[] words = new int[spirv.length / Integer.BYTES];
        ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        if (words.length < HEADER_WORDS || words[0] != MAGIC) return "can't be read";
        SpirvSideEffects module = new SpirvSideEffects();
        for (int at = HEADER_WORDS; at < words.length; at += words[at] >>> 16) {
            int count = words[at] >>> 16;
            if (count == 0 || at + count > words.length) return "can't be read";
            String effect = module.record(words, at);
            if (effect != null) return effect;
        }
        return null;
    }

    /** What the instruction at {@code at} does beyond its own invocation, or null. */
    private String record(int[] words, int at) {
        int opcode = words[at] & 0xFFFF;
        switch (opcode) {
            case OP_TYPE_POINTER -> pointerTypes.put(words[at + 1], words[at + 2]);
            case OP_VARIABLE, OP_FUNCTION_PARAMETER, OP_ACCESS_CHAIN, OP_IN_BOUNDS_ACCESS_CHAIN -> {
                if (OWN_STORAGE.contains(pointerTypes.getOrDefault(words[at + 1], -1))) own.add(words[at + 2]);
            }
            case OP_CAPABILITY -> {
                return SUBGROUPS.contains(words[at + 1]) ? "uses subgroup operations" : null;
            }
            case OP_STORE, OP_COPY_MEMORY, OP_COPY_MEMORY_SIZED -> {
                return own.contains(words[at + 1]) ? null : "writes memory";
            }
            case OP_IMAGE_WRITE -> {
                return "writes an image";
            }
            default -> { }
        }
        boolean atomic = opcode >= OP_ATOMIC_LOAD && opcode <= OP_ATOMIC_XOR || FLOAT_ATOMICS.contains(opcode);
        return atomic ? "uses atomics" : null;
    }
}
