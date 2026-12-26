// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.upscale.UpscaleFrame;
import net.chimera.upscale.UpscaleInstance;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.nmemCallocChecked;
import static org.lwjgl.system.MemoryUtil.nmemFree;

/**
 * One FSR upscaler, for a fixed render and window size. It takes the jitter, motion and depth as DLSS does, writes an
 * alpha of 1, and sharpens itself.
 */
public final class FsrContext implements UpscaleInstance {
    /** Struct types of ffx_upscale.h. */
    private static final long DISPATCH_UPSCALE = 0x00010001;
    private static final long UPSCALE_VERSION = 0x0001000b;
    /** FFX_UPSCALER_VERSION, the header's 4.1.2, whatever version then runs. */
    private static final int HEADER_VERSION = 4 << 22 | 1 << 12 | 2;
    /** FfxApiCreateContextUpscaleFlags: FSR's own exposure, HDR colour with it, and colour encoded for display. */
    private static final int AUTO_EXPOSURE = 1 << 5;
    private static final int HDR = 1 | AUTO_EXPOSURE;
    private static final int DISPLAY = 1 << 8;
    private static final int CHECK_INPUTS = 1 << 7;
    /** FfxApiDispatchFsrUpscaleFlags: that the encoding is sRGB's. */
    private static final int SRGB = 1 << 1;
    static final int CREATE_BYTES = 48;
    static final int VERSION_BYTES = 24;
    static final int DISPATCH_BYTES = 432;

    private final FsrApi api;
    /** Linear colour past 1; else the colour is encoded, as in the pack's finished frame. */
    private final boolean hdr;
    private final int flags;
    private final int renderWidth;
    private final int renderHeight;
    private final int displayWidth;
    private final int displayHeight;
    /** The structs the context was made from, which ffx_api.h asks to outlive it. */
    private long descriptions;
    private long context;

    FsrContext(FsrApi api, boolean fsr4, boolean hdr, int renderWidth, int renderHeight, int displayWidth,
            int displayHeight) {
        this.api = api;
        this.hdr = hdr;
        this.flags = flags(fsr4, hdr, Boolean.getBoolean("chimera.fsr.check"));
        this.renderWidth = renderWidth;
        this.renderHeight = renderHeight;
        this.displayWidth = displayWidth;
        this.displayHeight = displayHeight;
    }

    /** Makes the upscaler, its images and pipelines; {@code hdr} for linear colour past 1, not encoded colour. */
    static FsrContext create(FsrApi api, FsrApi.Version version, int renderWidth, int renderHeight, int displayWidth,
            int displayHeight, boolean hdr) {
        FsrContext made = new FsrContext(api, version.major() >= 4, hdr, renderWidth, renderHeight, displayWidth,
                displayHeight);
        made.descriptions = nmemCallocChecked(1,
                CREATE_BYTES + VERSION_BYTES + FsrApi.BACKEND_BYTES + FsrApi.OVERRIDE_BYTES);
        try {
            long backend = made.descriptions + CREATE_BYTES + VERSION_BYTES;
            long next = FsrApi.override(backend + FsrApi.BACKEND_BYTES, NULL, version);
            next = api.backend(backend, next);
            next = version(made.descriptions + CREATE_BYTES, next);
            made.context = api.create(made.creation(made.descriptions, next));
            return made;
        } catch (RuntimeException failure) {
            nmemFree(made.descriptions);
            throw failure;
        }
    }

    /** Writes ffxCreateContextDescUpscaleVersion, the headers these structs follow, at {@code address}. */
    static long version(long address, long next) {
        return new FsrStruct(address, VERSION_BYTES, UPSCALE_VERSION, next).number(HEADER_VERSION).address();
    }

    /** AMD advises FSR 4's own exposure for any colour; for encoded colour it gives FSR 3.1 nothing. */
    static int flags(boolean fsr4, boolean hdr, boolean check) {
        return (hdr ? HDR : fsr4 ? DISPLAY | AUTO_EXPOSURE : DISPLAY) | (check ? CHECK_INPUTS : 0);
    }

    /** Writes ffxCreateContextDescUpscale at {@code address}. */
    long creation(long address, long next) {
        return new FsrStruct(address, CREATE_BYTES, FsrApi.UPSCALE, next).number(flags)
                .number(renderWidth).number(renderHeight).number(displayWidth).number(displayHeight)
                .pointer(FsrLog.INSTANCE.address()).address();
    }

    @Override
    public void evaluate(VkCommandBuffer command, UpscaleFrame frame) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            api.dispatch(context, dispatch(stack.ncalloc(8, 1, DISPATCH_BYTES), command.address(), frame));
        }
        Fsr.dispatched();
    }

    /** The version that runs and the inputs it asks for, in AMD's words. */
    String describe() {
        return api.running(context) + ", which " + api.inputs(context);
    }

    /** Writes ffxDispatchDescUpscale for {@code frame} at {@code address}. */
    long dispatch(long address, long command, UpscaleFrame frame) {
        return new FsrStruct(address, DISPATCH_BYTES, DISPATCH_UPSCALE, NULL).pointer(command)
                .resource(frame.color(), FsrStruct.COMPUTE_READ).resource(frame.depth(), FsrStruct.COMPUTE_READ)
                .resource(frame.motion(), FsrStruct.COMPUTE_READ)
                // no exposure, reactive mask, or transparency and composition mask
                .resource(null, 0).resource(null, 0).resource(null, 0)
                .resource(frame.output(), FsrStruct.UNORDERED_ACCESS)
                .real(frame.jitterX()).real(frame.jitterY()).real(frame.motionScaleX()).real(frame.motionScaleY())
                .number(renderWidth).number(renderHeight).number(displayWidth).number(displayHeight)
                .flag(frame.sharpness() > 0).real(frame.sharpness()).real(frame.view().millis())
                // the pre-exposure
                .real(1).flag(frame.reset()).real(frame.view().near()).real(frame.view().far())
                .real(frame.view().fieldOfView())
                // a block is a metre
                .real(1).number(hdr ? 0 : SRGB).address();
    }

    @Override
    public boolean sharpens() {
        return true;
    }

    @Override
    public void close() {
        if (context == NULL) return;
        api.destroy(context);
        context = NULL;
        nmemFree(descriptions);
    }
}
