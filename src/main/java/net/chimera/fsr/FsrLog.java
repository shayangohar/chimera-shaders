// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.libffi.FFICIF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memUTF16Safe;
import static org.lwjgl.system.libffi.LibFFI.FFI_DEFAULT_ABI;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_void;

/** FSR's messages (ffxApiMessage), into debug.log. AMD keeps the pointer for the session, so it is never freed. */
final class FsrLog extends Callback implements CallbackI {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final FFICIF CIF = apiCreateCIF(FFI_DEFAULT_ABI, ffi_type_void, ffi_type_uint32,
            ffi_type_pointer);

    static final FsrLog INSTANCE = new FsrLog();

    /** AMD's last error in the call that runs. */
    private String lastError;

    private FsrLog() {
        super(CIF);
    }

    @Override
    public FFICIF getCallInterface() {
        return CIF;
    }

    @Override
    public void callback(long ret, long args) {
        said(memGetInt(memGetAddress(args)), memUTF16Safe(memGetAddress(memGetAddress(args + Long.BYTES))));
    }

    /** A message of AMD's, an error where {@code type} is 0. */
    void said(int type, String message) {
        if (message == null || message.isBlank()) return;
        if (type == 0) lastError = message.strip();
        LOGGER.debug("[chimera] fsr: {}{}", type == 0 ? "error: " : "", message.strip());
    }

    /** Before a call, so that its failure quotes no older error. */
    void forget() {
        lastError = null;
    }

    /** The last error since {@link #forget}, or null. */
    String lastError() {
        return lastError;
    }
}
