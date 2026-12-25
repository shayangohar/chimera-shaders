// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.upscale.UpscaleFrame;
import net.chimera.upscale.UpscaleInstance;
import net.chimera.upscale.UpscaleQuality;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutByte;
import static org.lwjgl.system.MemoryUtil.memPutInt;

/** One DLSS Super Resolution instance, for a fixed render and display size. */
public final class DlssFeature implements UpscaleInstance {
    /** NVSDK_NGX_DLSS_Feature_Flags. */
    public static final int FLAG_HDR = 1;
    public static final int FLAG_LOW_RES_MOTION_VECTORS = 1 << 1;
    public static final int FLAG_AUTO_EXPOSURE = 1 << 6;
    public static final int FLAG_ALPHA_UPSCALING = 1 << 7;
    /** Display-ready colour (LDR), motion vectors at the render size, standard depth with far at 1. */
    public static final int DISPLAY_READY = FLAG_LOW_RES_MOTION_VECTORS;

    private final Ngx ngx;
    private final NgxParameters parameters;
    private final int renderWidth;
    private final int renderHeight;
    private long handle;

    private DlssFeature(Ngx ngx, NgxParameters parameters, long handle, int renderWidth, int renderHeight) {
        this.ngx = ngx;
        this.parameters = parameters;
        this.handle = handle;
        this.renderWidth = renderWidth;
        this.renderHeight = renderHeight;
    }

    /**
     * Records DLSS's creation into {@code command}, which must be submitted before the first evaluate. NGX reads
     * the model {@code preset} only here.
     */
    public static DlssFeature create(Ngx ngx, VkCommandBuffer command, int renderWidth, int renderHeight,
            int displayWidth, int displayHeight, UpscaleQuality quality, Ngx.Preset preset, int flags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer out = stack.callocPointer(1);
            Ngx.check("parameter allocation", ngx.core.allocateParameters(memAddress(out)));
            NgxParameters parameters = new NgxParameters(out.get(0), ngx.layout);
            parameters.setUnsigned("CreationNodeMask", 1);
            parameters.setUnsigned("VisibilityNodeMask", 1);
            parameters.setUnsigned("Width", renderWidth);
            parameters.setUnsigned("Height", renderHeight);
            parameters.setUnsigned("OutWidth", displayWidth);
            parameters.setUnsigned("OutHeight", displayHeight);
            parameters.setInt("PerfQualityValue", Ngx.perfQuality(quality));
            if (preset != Ngx.Preset.AUTO) parameters.setUnsigned(presetHint(quality), preset.value);
            parameters.setInt("DLSS.Feature.Create.Flags", flags);
            parameters.setInt("DLSS.Enable.Output.Subrects", 0);
            PointerBuffer feature = stack.callocPointer(1);
            int result = ngx.core.createFeature(ngx.device.address(), command.address(),
                    Ngx.FEATURE_SUPER_SAMPLING, parameters.address(), memAddress(feature));
            if (!NgxCore.succeeded(result)) {
                ngx.core.destroyParameters(parameters.address());
                Ngx.check("DLSS creation", result);
            }
            return new DlssFeature(ngx, parameters, feature.get(0), renderWidth, renderHeight);
        }
    }

    /** NGX's model hint for {@code quality}'s mode (NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_*). */
    static String presetHint(UpscaleQuality quality) {
        return "DLSS.Hint.Render.Preset." + switch (quality) {
            case DLAA -> "DLAA";
            case QUALITY -> "Quality";
            case BALANCED -> "Balanced";
            case PERFORMANCE -> "Performance";
            case ULTRA_PERFORMANCE -> "UltraPerformance";
        };
    }

    @Override
    public void evaluate(VkCommandBuffer command, UpscaleFrame frame) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            parameters.setPointer("Color", resource(stack, frame.color(), false));
            parameters.setPointer("Depth", resource(stack, frame.depth(), false));
            parameters.setPointer("MotionVectors", resource(stack, frame.motion(), false));
            parameters.setPointer("Output", resource(stack, frame.output(), true));
            parameters.setFloat("Jitter.Offset.X", frame.jitterX());
            parameters.setFloat("Jitter.Offset.Y", frame.jitterY());
            parameters.setFloat("MV.Scale.X", frame.motionScaleX());
            parameters.setFloat("MV.Scale.Y", frame.motionScaleY());
            parameters.setInt("Reset", frame.reset() ? 1 : 0);
            parameters.setUnsigned("DLSS.Render.Subrect.Dimensions.Width", renderWidth);
            parameters.setUnsigned("DLSS.Render.Subrect.Dimensions.Height", renderHeight);
            parameters.setFloat("DLSS.Pre.Exposure", 1.0f);
            parameters.setFloat("DLSS.Exposure.Scale", 1.0f);
            Ngx.check("DLSS evaluate",
                    ngx.core.evaluateFeature(command.address(), handle, parameters.address()));
        }
    }

    /** NVSDK_NGX_Resource_VK for an image view: the view info, then its type and read-write flag. */
    private static long resource(MemoryStack stack, UpscaleFrame.Image image, boolean readWrite) {
        ByteBuffer resource = stack.calloc(8, 56);
        long address = memAddress(resource);
        memPutAddress(address, image.view());
        memPutAddress(address + 8, image.image());
        memPutInt(address + 16, image.aspect());
        memPutInt(address + 24, 1);
        memPutInt(address + 32, 1);
        memPutInt(address + 36, image.format());
        memPutInt(address + 40, image.width());
        memPutInt(address + 44, image.height());
        memPutByte(address + 52, (byte) (readWrite ? 1 : 0));
        return address;
    }

    @Override
    public void close() {
        if (handle == NULL) return;
        ngx.core.releaseFeature(handle);
        ngx.core.destroyParameters(parameters.address());
        handle = NULL;
    }
}
