// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;

import java.nio.ByteBuffer;

import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.libffi.LibFFI.FFI_DEFAULT_ABI;
import static org.lwjgl.system.libffi.LibFFI.ffi_call;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_float;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_sint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint64;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_void;

/** A C function signature, called through libffi: a Long for a pointer or 64-bit word, an Integer, a Float. */
public final class NativeCall {
    private final FFICIF cif;
    private final FFIType result;
    private final FFIType[] arguments;

    private NativeCall(FFIType result, FFIType... arguments) {
        this.cif = apiCreateCIF(FFI_DEFAULT_ABI, result, arguments);
        this.result = result;
        this.arguments = arguments.clone();
    }

    public static NativeCall returningInt(FFIType... arguments) {
        return new NativeCall(ffi_type_sint32, arguments);
    }

    public static NativeCall returningPointer(FFIType... arguments) {
        return new NativeCall(ffi_type_pointer, arguments);
    }

    static NativeCall returningVoid(FFIType... arguments) {
        return new NativeCall(ffi_type_void, arguments);
    }

    /** Calls {@code function}; returns its int result, or 0 for void. */
    public int call(long function, Object... values) {
        return (int) callWord(function, values);
    }

    /** Calls {@code function}; returns its result as a 64-bit word, a pointer whole. */
    public long callWord(long function, Object... values) {
        if (function == NULL) throw new IllegalStateException("no such native function");
        if (values.length != arguments.length) {
            throw new IllegalArgumentException(arguments.length + " arguments expected, " + values.length + " given");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pointers = stack.mallocPointer(values.length);
            for (int index = 0; index < values.length; index++) {
                pointers.put(index, memAddress(argument(stack, arguments[index], values[index])));
            }
            ByteBuffer returned = stack.calloc(8, 8);
            ffi_call(cif, function, returned, pointers);
            if (result == ffi_type_void) return 0;
            return result == ffi_type_pointer ? returned.getLong(0) : returned.getInt(0);
        }
    }

    private static ByteBuffer argument(MemoryStack stack, FFIType type, Object value) {
        ByteBuffer slot = stack.calloc(8, 8);
        if ((type == ffi_type_pointer || type == ffi_type_uint64) && value instanceof Long word) {
            slot.putLong(0, word);
        } else if ((type == ffi_type_sint32 || type == ffi_type_uint32) && value instanceof Integer number) {
            slot.putInt(0, number);
        } else if (type == ffi_type_float && value instanceof Float number) {
            slot.putFloat(0, number);
        } else {
            throw new IllegalArgumentException("argument " + value + " does not fit its native type");
        }
        return slot;
    }
}
