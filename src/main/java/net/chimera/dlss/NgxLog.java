// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.libffi.FFICIF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memUTF8Safe;
import static org.lwjgl.system.libffi.LibFFI.FFI_DEFAULT_ABI;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_sint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_void;

/** NGX's log lines, into debug.log. NGX may call from any thread, and after shutdown, so it is never freed. */
final class NgxLog extends Callback implements CallbackI {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final FFICIF CIF = apiCreateCIF(FFI_DEFAULT_ABI, ffi_type_void, ffi_type_pointer,
            ffi_type_sint32, ffi_type_sint32);

    static final NgxLog INSTANCE = new NgxLog();

    private NgxLog() {
        super(CIF);
    }

    @Override
    public FFICIF getCallInterface() {
        return CIF;
    }

    @Override
    public void callback(long ret, long args) {
        String message = memUTF8Safe(memGetAddress(memGetAddress(args)));
        if (message != null && !message.isBlank()) LOGGER.debug("[chimera] ngx: {}", message.strip());
    }
}
