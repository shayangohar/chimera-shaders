// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.upscale.UpscaleFrame;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.system.MemoryUtil.memGetByte;
import static org.lwjgl.system.MemoryUtil.memGetFloat;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.vulkan.VK10.*;

/** The structs Chimera hands FSR, held against AMD's headers from {@code -Pchimera.fsr.dir}. */
final class FsrStructTest {
    private static final String CREATE = "ffxCreateContextDescUpscale";
    private static final String DISPATCH = "ffxDispatchDescUpscale";

    @Test
    void eachStructIsAsLongAsAmds() throws IOException {
        CHeader amd = headers();
        assertEquals(amd.size(CREATE), FsrContext.CREATE_BYTES);
        assertEquals(amd.size("ffxCreateContextDescUpscaleVersion"), FsrContext.VERSION_BYTES);
        assertEquals(amd.size(DISPATCH), FsrContext.DISPATCH_BYTES);
        assertEquals(amd.size("ffxCreateBackendVKDesc"), FsrApi.BACKEND_BYTES);
        assertEquals(amd.size("ffxOverrideVersion"), FsrApi.OVERRIDE_BYTES);
        assertEquals(amd.size("ffxQueryDescGetVersions"), FsrApi.VERSIONS_BYTES);
        assertEquals(amd.size("ffxConfigureDescGlobalDebug"), FsrApi.DEBUG_BYTES);
    }

    @Test
    void theContextsFieldsLandWhereAmdReadsThem() throws IOException {
        CHeader amd = headers();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long at = new FsrContext(null, 1706, 960, 2560, 1440)
                    .creation(stack.ncalloc(8, 1, FsrContext.CREATE_BYTES), 77, true);
            assertEquals(77, memGetLong(at + amd.offset(CREATE, "header.pNext")));
            // FFX_UPSCALE_ENABLE_HIGH_DYNAMIC_RANGE and FFX_UPSCALE_ENABLE_AUTO_EXPOSURE
            assertEquals(0b100001, memGetInt(at + amd.offset(CREATE, "flags")));
            assertEquals(1706, memGetInt(at + amd.offset(CREATE, "maxRenderSize.width")));
            assertEquals(960, memGetInt(at + amd.offset(CREATE, "maxRenderSize.height")));
            assertEquals(2560, memGetInt(at + amd.offset(CREATE, "maxUpscaleSize.width")));
            assertEquals(1440, memGetInt(at + amd.offset(CREATE, "maxUpscaleSize.height")));
            assertEquals(FsrLog.INSTANCE.address(), memGetLong(at + amd.offset(CREATE, "fpMessage")));
        }
    }

    @Test
    void aFramesFieldsLandWhereAmdReadsThem() throws IOException {
        CHeader amd = headers();
        UpscaleFrame frame = new UpscaleFrame(image(11, VK_FORMAT_R8G8B8A8_UNORM, 1706),
                image(12, VK_FORMAT_D32_SFLOAT_S8_UINT, 1706), image(13, VK_FORMAT_R16G16_SFLOAT, 1706),
                image(14, VK_FORMAT_R16G16B16A16_SFLOAT, 2560), 0.1F, 0.2F, 0.3F, 0.4F, true, 0.5F,
                new UpscaleFrame.View(0.6F, 0.7F, 0.8F, 0.9F));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long at = new FsrContext(null, 1706, 960, 2560, 1440)
                    .dispatch(stack.ncalloc(8, 1, FsrContext.DISPATCH_BYTES), 99, frame);
            assertEquals(99, memGetLong(at + amd.offset(DISPATCH, "commandList")));
            // FFX_API_SURFACE_FORMAT_R8G8B8A8_UNORM, sampled in FFX_API_RESOURCE_STATE_COMPUTE_READ
            assertResource(amd, at, "color", new int[] {11, 10, 1706, 0, 4});
            // R32_FLOAT, a depth and stencil target
            assertResource(amd, at, "depth", new int[] {12, 28, 1706, 0b100100, 4});
            assertResource(amd, at, "motionVectors", new int[] {13, 18, 1706, 0, 4});
            // R16G16B16A16_FLOAT, stored to in FFX_API_RESOURCE_STATE_UNORDERED_ACCESS
            assertResource(amd, at, "output", new int[] {14, 4, 2560, 0b10, 2});
            for (String left : new String[] {"exposure", "reactive", "transparencyAndComposition"}) {
                assertEquals(0, memGetLong(at + amd.offset(DISPATCH, left + ".resource")), left);
            }
            assertEquals(1706, memGetInt(at + amd.offset(DISPATCH, "renderSize.width")));
            assertEquals(1440, memGetInt(at + amd.offset(DISPATCH, "upscaleSize.height")));
            assertEquals(1, memGetByte(at + amd.offset(DISPATCH, "enableSharpening")));
            assertEquals(1, memGetByte(at + amd.offset(DISPATCH, "reset")));
            Object[][] reals = {{"jitterOffset.x", 0.1F}, {"jitterOffset.y", 0.2F}, {"motionVectorScale.x", 0.3F},
                    {"motionVectorScale.y", 0.4F}, {"sharpness", 0.5F}, {"cameraNear", 0.6F}, {"cameraFar", 0.7F},
                    {"cameraFovAngleVertical", 0.8F}, {"frameTimeDelta", 0.9F}, {"preExposure", 1F},
                    {"viewSpaceToMetersFactor", 1F}};
            for (Object[] real : reals) {
                assertEquals((float) real[1], memGetFloat(at + amd.offset(DISPATCH, (String) real[0])),
                        (String) real[0]);
            }
        }
    }

    /** {@code expected}: the image, its format, width, usage and state. */
    private static void assertResource(CHeader amd, long at, String name, int[] expected) {
        assertEquals(expected[0], memGetLong(at + amd.offset(DISPATCH, name + ".resource")), name);
        // FFX_API_RESOURCE_TYPE_TEXTURE2D
        assertEquals(2, memGetInt(at + amd.offset(DISPATCH, name + ".description.type")), name);
        String[] fields = {"description.format", "description.width", "description.usage", "state"};
        for (int field = 0; field < fields.length; field++) {
            assertEquals(expected[field + 1], memGetInt(at + amd.offset(DISPATCH, name + "." + fields[field])),
                    name + "." + fields[field]);
        }
    }

    /** A struct written short, or past its end, is refused before AMD sees it. */
    @Test
    void aStructOfTheWrongLengthIsRefused() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FsrStruct brief = new FsrStruct(stack.ncalloc(8, 1, 32), 32, 1, 0).number(1);
            assertThrows(IllegalStateException.class, brief::address);
            FsrStruct full = brief.pointer(2);
            full.address();
            assertThrows(IllegalStateException.class, () -> full.number(3));
        }
    }

    private static UpscaleFrame.Image image(long image, int format, int width) {
        return new UpscaleFrame.Image(0, image, format, width, width * 9 / 16, 0);
    }

    private static CHeader headers() throws IOException {
        Path sdk = FsrTestDevice.sdk();
        return new CHeader(sdk.resolve("api/include/ffx_api.h"), sdk.resolve("api/include/ffx_api_types.h"),
                sdk.resolve("api/include/vk/ffx_api_vk.h"), sdk.resolve("upscalers/include/ffx_upscale.h"));
    }
}
