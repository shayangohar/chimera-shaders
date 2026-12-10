// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.libffi.FFICIF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memUTF8Safe;
import static org.lwjgl.system.libffi.LibFFI.FFI_DEFAULT_ABI;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_void;

/**
 * Streamline's log lines, into debug.log, with its last error kept for a failure report. Streamline calls from its
 * own threads, and after shutdown, so it is never freed.
 */
final class StreamlineLog extends Callback implements CallbackI {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final FFICIF CIF = apiCreateCIF(FFI_DEFAULT_ABI, ffi_type_void, ffi_type_uint32,
            ffi_type_pointer);
    /** sl::LogType::eError. */
    private static final int ERROR = 2;

    static final StreamlineLog INSTANCE = new StreamlineLog();

    private volatile String lastError;

    private StreamlineLog() {
        super(CIF);
    }

    @Override
    public FFICIF getCallInterface() {
        return CIF;
    }

    @Override
    public void callback(long ret, long args) {
        int type = memGetInt(memGetAddress(args));
        String message = memUTF8Safe(memGetAddress(memGetAddress(args + Long.BYTES)));
        if (message == null || message.isBlank()) return;
        String line = message.strip();
        if (type == ERROR) lastError = line;
        LOGGER.debug("[chimera] streamline: {}", line);
    }

    /** Streamline's last error line, or null. */
    String lastError() {
        return lastError;
    }
}
