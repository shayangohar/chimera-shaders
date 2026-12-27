// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;
import net.chimera.upscale.UpscaleFrame;
import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.libffi.FFICIF;

import static org.lwjgl.system.APIUtil.apiClosureRet;
import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.nmemCallocChecked;
import static org.lwjgl.system.MemoryUtil.nmemFree;
import static org.lwjgl.system.libffi.LibFFI.FFI_DEFAULT_ABI;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;

/** AMD's frame generator (ffx_framegeneration.h) for one render and window size, on the game's own queue. */
final class FsrFrameContext implements AutoCloseable {
    /** Struct types. */
    static final long CREATE = 0x00020001;
    /** FFX_API_EFFECT_ID_FRAMEGENERATION. */
    static final long EFFECT = 0x00020000;
    private static final long CONFIGURE = 0x00020002;
    private static final long INTERFACELESS_FORMAT = 0x00020009;
    private static final long PREPARE = 0x0002000c;
    private static final long VERSION = 0x0002000e;
    /** FFX_FRAMEGENERATION_VERSION, the header's 4.0.2, whatever version then runs. */
    private static final int HEADER_VERSION = 4 << 22 | 2;
    /** FfxApiCreateContextFramegenerationFlags. */
    private static final int CHECK_INPUTS = 1 << 6;
    /** FfxApiDispatchFramegenerationFlags: bars at the sides of each generated frame, and lines that show the pace. */
    private static final int DEBUG_LINES = 1 | 1 << 1 | 1 << 4;
    private static final int NO_SWAPCHAIN = 1 << 3;
    static final int CREATE_BYTES = 40;
    static final int FORMAT_BYTES = 24;
    static final int VERSION_BYTES = 24;
    static final int CONFIGURE_BYTES = 144;
    static final int PREPARE_BYTES = 232;

    /** Records a generated frame when AMD's swapchain asks, inside the game's present on its own thread. */
    private final class Generate extends Callback implements CallbackI {
        private static final FFICIF CIF = apiCreateCIF(FFI_DEFAULT_ABI, ffi_type_uint32, ffi_type_pointer,
                ffi_type_pointer);

        Generate() {
            super(CIF);
        }

        @Override
        public FFICIF getCallInterface() {
            return CIF;
        }

        @Override
        public void callback(long ret, long args) {
            int result = generate(memGetAddress(memGetAddress(args)));
            if (result != 0) refused = result;
            apiClosureRet(ret, result);
        }
    }

    private final FsrApi api;
    private final int width;
    private final int height;
    private final int renderWidth;
    private final int renderHeight;
    private final int flags;
    private final Generate generate = new Generate();
    /** The structs the context was made from, which ffx_api.h asks to outlive it. */
    private long descriptions;
    private long context;
    /** AMD's return code for a generated frame it refused, until asked for; zero while all went well. */
    private int refused;

    FsrFrameContext(FsrApi api, FrameInputs inputs) {
        this.api = api;
        this.width = inputs.colour().width();
        this.height = inputs.colour().height();
        this.renderWidth = inputs.depth().width();
        this.renderHeight = inputs.depth().height();
        this.flags = Boolean.getBoolean("chimera.fsr.lines") ? DEBUG_LINES : 0;
    }

    /** A generator for {@code inputs}' sizes, whose frames go to a window in {@code format}. */
    static FsrFrameContext create(FsrApi api, FsrApi.Version version, FrameInputs inputs, int format) {
        for (int shown : new int[] {format, inputs.colour().format()}) {
            if (FsrStruct.format(shown) == 0) throw new IllegalStateException("AMD has no name for format " + shown);
        }
        FsrFrameContext made = new FsrFrameContext(api, inputs);
        made.descriptions = nmemCallocChecked(1,
                CREATE_BYTES + FORMAT_BYTES + VERSION_BYTES + FsrApi.BACKEND_BYTES + FsrApi.OVERRIDE_BYTES);
        try {
            long backend = made.descriptions + CREATE_BYTES + FORMAT_BYTES + VERSION_BYTES;
            long next = FsrApi.override(backend + FsrApi.BACKEND_BYTES, NULL, version);
            next = api.backend(backend, next);
            next = version(made.descriptions + CREATE_BYTES + FORMAT_BYTES, next);
            next = new FsrStruct(made.descriptions + CREATE_BYTES, FORMAT_BYTES, INTERFACELESS_FORMAT, next)
                    .number(FsrStruct.format(inputs.colour().format())).address();
            made.context = api.create(made.creation(made.descriptions, next, format));
            return made;
        } catch (RuntimeException failure) {
            made.close();
            throw failure;
        }
    }

    /** Writes ffxCreateContextDescFrameGenerationVersion at {@code address}. */
    static long version(long address, long next) {
        return new FsrStruct(address, VERSION_BYTES, VERSION, next).number(HEADER_VERSION).address();
    }

    /** Writes ffxCreateContextDescFrameGeneration: depth near at 0, and all work on the game's queue. */
    long creation(long address, long next, int format) {
        return new FsrStruct(address, CREATE_BYTES, CREATE, next)
                .number(Boolean.getBoolean("chimera.fsr.check") ? CHECK_INPUTS : 0).number(width).number(height)
                .number(renderWidth).number(renderHeight).number(FsrStruct.format(format))
                .address();
    }

    /** Whether it was made for {@code inputs}' sizes. */
    boolean fits(FrameInputs inputs) {
        return inputs.colour().width() == width && inputs.colour().height() == height
                && inputs.depth().width() == renderWidth && inputs.depth().height() == renderHeight;
    }

    /** Generation on, with the frame before the interface, or off for a null {@code colour}. */
    void configure(long swapchain, FrameInputs.Image colour, long frame) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            api.configure(context, configuration(stack.ncalloc(8, 1, CONFIGURE_BYTES), swapchain, colour, frame));
        }
    }

    /** Writes ffxConfigureDescFrameGeneration; no {@code swapchain} leaves the frames to the caller. */
    long configuration(long address, long swapchain, FrameInputs.Image colour, long frame) {
        return new FsrStruct(address, CONFIGURE_BYTES, CONFIGURE, NULL).pointer(swapchain)
                // no interface callback: AMD's own copies the frame
                .pointer(NULL).pointer(NULL).pointer(generate.address()).pointer(NULL)
                // no async compute
                .flag(colour != null).flag(false).resource(image(colour), FsrStruct.COMPUTE_READ)
                .number(swapchain == NULL ? flags | NO_SWAPCHAIN : flags).flag(false)
                .number(0).number(0).number(width).number(height).word(frame).address();
    }

    /** Records what the generator keeps of the frame. */
    void prepare(long command, FrameInputs inputs, long frame) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            api.dispatch(context, preparation(stack.ncalloc(8, 1, PREPARE_BYTES), command, inputs, frame));
        }
    }

    /** Writes ffxDispatchDescFrameGenerationPrepareV2; motion comes in render pixels, and a block is a metre. */
    long preparation(long address, long command, FrameInputs inputs, long frame) {
        FrameInputs.Camera camera = inputs.camera();
        FsrStruct struct = new FsrStruct(address, PREPARE_BYTES, PREPARE, NULL).word(frame).number(flags)
                .pointer(command).number(inputs.depth().width()).number(inputs.depth().height())
                .real(camera.jitterX()).real(camera.jitterY()).real(1).real(1).real(inputs.millis())
                .flag(camera.reset()).real(camera.near()).real(camera.far()).real(camera.fov()).real(1)
                .resource(image(inputs.depth()), FsrStruct.COMPUTE_READ)
                .resource(image(inputs.motion()), FsrStruct.COMPUTE_READ);
        for (float[] vector : new float[][] {camera.position(), camera.up(), camera.right(), camera.forward()}) {
            struct.real(vector[0]).real(vector[1]).real(vector[2]);
        }
        return struct.address();
    }

    /** Records a generated frame from AMD's own ffxDispatchDescFrameGeneration; the FfxApiReturnCodes. */
    int generate(long dispatch) {
        return api.dispatchResult(context, dispatch);
    }

    private static UpscaleFrame.Image image(FrameInputs.Image image) {
        return image == null ? null : new UpscaleFrame.Image(image.view(), image.image(), image.format(),
                image.width(), image.height(), 0);
    }

    /** AMD's return code for the last generated frame it refused since this was last asked; zero for none. */
    int takeRefusal() {
        int result = refused;
        refused = 0;
        return result;
    }

    /** The version that runs, in AMD's words. */
    String running() {
        return api.running(context);
    }

    @Override
    public void close() {
        if (context != NULL) api.destroy(context);
        context = NULL;
        if (descriptions != NULL) nmemFree(descriptions);
        descriptions = NULL;
        generate.free();
    }
}
