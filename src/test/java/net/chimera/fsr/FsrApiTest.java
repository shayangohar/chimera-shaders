// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.system.MemoryUtil.memPutAddress;

/** What Chimera makes of the answers of AMD's library, without the library. */
final class FsrApiTest {
    /** The library's answers by the type of the struct it is asked with; every other call succeeds. */
    private final Map<Long, Integer> answers = new HashMap<>();
    private final FsrApi api = new FsrApi((function, context, desc) -> {
        if (function.equals("ffxCreateContext")) memPutAddress(context, 5);
        return desc == 0 ? 0 : answers.getOrDefault(memGetLong(desc), 0);
    }, new FsrApi.Device(1, 2, 3));

    /**
     * What is asked for the log alone never fails what runs: AMD's oldest driver has no list of inputs, and AMD's
     * 3.1.7 swapchain no version.
     */
    @Test
    void aQuestionForTheLogNeverFails() {
        answers.put(0x6L, 6);
        answers.put(0x0001000aL, 7);
        assertTrue(api.running(5).contains("FFX_API_RETURN_ERROR_PARAMETER"), api.running(5));
        assertTrue(api.inputs(5).contains("FFX_API_RETURN_PROVIDER_NO_SUPPORT_NEW_DESCTYPE"), api.inputs(5));
        FsrApi.Version old = new FsrApi.Version(1, "3.1.4 *");
        try (FsrContext context = FsrContext.create(api, old, 1280, 720, 1920, 1080, false)) {
            assertFalse(context.describe().isEmpty());
        }
    }

    /** A refusal names AMD's code, and quotes no error of an earlier call. */
    @Test
    void aRefusalQuotesNoOlderError() {
        answers.put(7L, 3);
        FsrLog.INSTANCE.said(0, "an upscaler's error");
        FsrApi.Refusal refused = assertThrows(FsrApi.Refusal.class, () -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                api.dispatch(5, new FsrStruct(stack.ncalloc(8, 1, 16), 16, 7, 0).address());
            }
        });
        assertEquals("FSR's dispatch failed: FFX_API_RETURN_ERROR_RUNTIME_ERROR", refused.getMessage());
    }
}
