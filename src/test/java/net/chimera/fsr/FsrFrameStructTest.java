// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.system.MemoryUtil.memGetByte;
import static org.lwjgl.system.MemoryUtil.memGetFloat;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

/** The structs of AMD's frame generation, held against its headers from {@code -Pchimera.fsr.dir}. */
final class FsrFrameStructTest {
    private static final String CREATE = "ffxCreateContextDescFrameGeneration";
    private static final String CONFIGURE = "ffxConfigureDescFrameGeneration";
    private static final String PREPARE = "ffxDispatchDescFrameGenerationPrepareV2";
    private static final String SWAPCHAIN = "ffxCreateContextDescFrameGenerationSwapChainVK";
    private static final String FUNCTIONS = "ffxQueryDescSwapchainReplacementFunctionsVK";

    private static final FrameInputs INPUTS = new FrameInputs(new FrameInputs.Camera(null, null, null, null, 0.1F,
            0.2F, 0, 0, new float[] {1, 2, 3}, new float[] {4, 5, 6}, new float[] {7, 8, 9},
            new float[] {10, 11, 12}, 0.05F, 512, 1.2F, 0, true), image(12, VK_FORMAT_R32_SFLOAT, 1706),
            image(13, VK_FORMAT_R16G16_SFLOAT, 1706), image(14, VK_FORMAT_R8G8B8A8_UNORM, 2560), 8.5F);

    private static FrameInputs.Image image(long image, int format, int width) {
        return new FrameInputs.Image(image, 0, 0, format, width, width * 9 / 16, 0);
    }

    @Test
    void eachStructIsAsLongAsAmds() throws IOException {
        CHeader amd = headers();
        assertEquals(amd.size(CREATE), FsrFrameContext.CREATE_BYTES);
        assertEquals(amd.size("ffxCreateContextDescFrameGenerationHudless"), FsrFrameContext.FORMAT_BYTES);
        assertEquals(amd.size("ffxCreateContextDescFrameGenerationVersion"), FsrFrameContext.VERSION_BYTES);
        assertEquals(amd.size(CONFIGURE), FsrFrameContext.CONFIGURE_BYTES);
        assertEquals(amd.size(PREPARE), FsrFrameContext.PREPARE_BYTES);
        assertEquals(amd.size(SWAPCHAIN), FsrSwapchain.CREATE_BYTES);
        assertEquals(amd.size("ffxCreateContextDescFrameGenerationSwapChainVersionVK"), FsrSwapchain.VERSION_BYTES);
        assertEquals(amd.size(FUNCTIONS), FsrSwapchain.FUNCTIONS_BYTES);
        assertEquals(amd.size("ffxConfigureDescGlobalDebug"), FsrApi.MESSAGES_BYTES);
        assertEquals(24, amd.offset("ffxConfigureDescGlobalDebug", "fpMessage"));
        assertEquals(amd.size("ffxDispatchDescFrameGenerationSwapChainWaitForPresentsVK"), FsrSwapchain.WAIT_BYTES);
        assertEquals(24, amd.offset(FUNCTIONS, "pOutDestroySwapchainFFXAPI"));
        assertEquals(32, amd.offset(FUNCTIONS, "pOutGetSwapchainImagesKHR"));
        assertEquals(40, amd.offset(FUNCTIONS, "pOutAcquireNextImageKHR"));
        assertEquals(48, amd.offset(FUNCTIONS, "pOutQueuePresentKHR"));
        assertEquals(32, amd.offset(SWAPCHAIN, "swapchain"));
        assertEquals(48, amd.offset(SWAPCHAIN, "createInfo"));
        assertEquals(152, amd.offset(SWAPCHAIN, "gameQueue"));
        assertEquals(176, amd.offset(SWAPCHAIN, "asyncComputeQueue"));
        assertEquals(200, amd.offset(SWAPCHAIN, "presentQueue"));
        assertEquals(224, amd.offset(SWAPCHAIN, "imageAcquireQueue"));
    }

    @Test
    void theFieldsLandWhereAmdReadsThem() throws IOException {
        CHeader amd = headers();
        FsrFrameContext context = new FsrFrameContext(null, INPUTS);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long made = context.creation(stack.ncalloc(8, 1, FsrFrameContext.CREATE_BYTES), 77,
                    VK_FORMAT_B8G8R8A8_UNORM);
            assertEquals(2560, memGetInt(made + amd.offset(CREATE, "displaySize.width")));
            assertEquals(959, memGetInt(made + amd.offset(CREATE, "maxRenderSize.height")));
            assertEquals(14, memGetInt(made + amd.offset(CREATE, "backBufferFormat")), "FfxApiSurfaceFormat");

            long on = context.configuration(stack.ncalloc(8, 1, FsrFrameContext.CONFIGURE_BYTES), 99,
                    INPUTS.colour(), 5);
            assertEquals(99, memGetLong(on + amd.offset(CONFIGURE, "swapChain")));
            assertEquals(1, memGetByte(on + amd.offset(CONFIGURE, "frameGenerationEnabled")));
            assertEquals(0, memGetByte(on + amd.offset(CONFIGURE, "allowAsyncWorkloads")));
            assertEquals(14, memGetLong(on + amd.offset(CONFIGURE, "HUDLessColor.resource")));
            assertEquals(2560, memGetInt(on + amd.offset(CONFIGURE, "generationRect.width")));
            assertEquals(5, memGetLong(on + amd.offset(CONFIGURE, "frameID")));
            long off = context.configuration(stack.ncalloc(8, 1, FsrFrameContext.CONFIGURE_BYTES), 0, null, 5);
            assertEquals(0, memGetByte(off + amd.offset(CONFIGURE, "frameGenerationEnabled")));
            assertEquals(0b1000, memGetInt(off + amd.offset(CONFIGURE, "flags")), "no swapchain to tell");

            assertPrepared(amd, context.preparation(stack.ncalloc(8, 1, FsrFrameContext.PREPARE_BYTES), 98, INPUTS,
                    6));
        } finally {
            context.close();
        }
    }

    private static void assertPrepared(CHeader amd, long at) {
        assertEquals(6, memGetLong(at + amd.offset(PREPARE, "frameID")));
        assertEquals(98, memGetLong(at + amd.offset(PREPARE, "commandList")));
        assertEquals(1706, memGetInt(at + amd.offset(PREPARE, "renderSize.width")));
        assertEquals(1, memGetByte(at + amd.offset(PREPARE, "reset")));
        assertEquals(12, memGetLong(at + amd.offset(PREPARE, "depth.resource")));
        assertEquals(28, memGetInt(at + amd.offset(PREPARE, "depth.description.format")), "R32_FLOAT");
        assertEquals(13, memGetLong(at + amd.offset(PREPARE, "motionVectors.resource")));
        Object[][] reals = {{"jitterOffset.y", 0.2F}, {"motionVectorScale.x", 1F}, {"frameTimeDelta", 8.5F},
                {"cameraNear", 0.05F}, {"cameraFar", 512F}, {"cameraFovAngleVertical", 1.2F},
                {"viewSpaceToMetersFactor", 1F}, {"cameraPosition", 1F}, {"cameraUp", 4F}, {"cameraRight", 7F},
                {"cameraForward", 10F}};
        for (Object[] real : reals) {
            assertEquals((float) real[1], memGetFloat(at + amd.offset(PREPARE, (String) real[0])), (String) real[0]);
        }
    }

    /** The offsets AMD's headers give, for a build without them. */
    @Test
    void theLastFieldsKeepTheirPlaces() {
        FsrFrameContext context = new FsrFrameContext(null, INPUTS);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long on = context.configuration(stack.ncalloc(8, 1, FsrFrameContext.CONFIGURE_BYTES), 99,
                    INPUTS.colour(), 5);
            assertEquals(5, memGetLong(on + 136), "frameID");
            long prepared = context.preparation(stack.ncalloc(8, 1, FsrFrameContext.PREPARE_BYTES), 98, INPUTS, 6);
            assertEquals(13, memGetLong(prepared + 136), "motionVectors");
            assertEquals(12, memGetFloat(prepared + 228), "the end of cameraForward");
        } finally {
            context.close();
        }
    }

    private static CHeader headers() throws IOException {
        Path sdk = FsrTestDevice.sdk();
        Path frames = sdk.resolve("framegeneration/include/ffx_framegeneration.h");
        assumeTrue(Files.exists(frames), "AMD's frame generation headers are in framegeneration/include");
        return new CHeader(sdk.resolve("api/include/ffx_api.h"), sdk.resolve("api/include/ffx_api_types.h"),
                sdk.resolve("api/include/vk/ffx_api_vk.h"), frames,
                sdk.resolve("framegeneration/include/vk/ffx_api_framegeneration_vk.h"));
    }
}
