// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;

import java.util.ArrayList;
import java.util.List;
import net.chimera.render.GrownBuffer;
import net.chimera.upscale.UpscaleJitter;
import net.minecraft.world.phys.Vec3;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Smooths the edges and colours of LODs, which are drawn a part of a pixel off in each frame and mixed with what the
 * frames before came to. Unlike Distant Horizons' own it keeps as much of those while the camera moves.
 */
final class LodAntiAliasing {
    static final int BYTES = 80;
    private static final int STEPS = 8;
    /** How much stays of the frames before. */
    static final float KEPT = 0.93F;
    private static final float SHARPNESS = 0.5F;

    /** The frame before, which the next one can only be mixed with if it drew too. */
    static final class Last {
        private Vec3 camera = Vec3.ZERO;
        private Matrix4f clip = new Matrix4f();
        private boolean bottomUp;
        private boolean drew;
        private boolean follows;

        void beginFrame() {
            follows = drew;
            drew = false;
        }

        void forget() {
            follows = false;
            drew = false;
        }

        /** How much of it stays in a frame whose rows go as {@code bottomUp} says. */
        float kept(boolean bottomUp) {
            return follows && this.bottomUp == bottomUp ? KEPT : 0;
        }

        /** From the clip space of a frame seen from {@code camera} to its own; neither is off. */
        Matrix4f back(Matrix4f clip, Vec3 camera) {
            return new Matrix4f().set(new Matrix4d(this.clip).translate(camera.x - this.camera.x,
                    camera.y - this.camera.y, camera.z - this.camera.z).mul(new Matrix4d(clip).invert()));
        }

        void drew(Matrix4f clip, Vec3 camera, boolean bottomUp) {
            this.clip = new Matrix4f(clip);
            this.camera = camera;
            this.bottomUp = bottomUp;
            drew = true;
        }
    }

    private final ScreenPass mix = new ScreenPass("antialias", BYTES, ScreenPass.Blend.REPLACE, "sampler2D",
            "sampler2D", "sampler2D");
    private final ScreenPass apply = new ScreenPass("antialias_apply", BYTES, ScreenPass.Blend.OVER, "sampler2D");
    /** For each frame under way. */
    private final List<GrownBuffer> values = new ArrayList<>();
    private VulkanImage smoothed;
    private VulkanImage before;
    private final Last last = new Last();
    private int step;

    static boolean fits(VulkanImage world) {
        return (world.getUsage() & VK_IMAGE_USAGE_SAMPLED_BIT) != 0;
    }

    void prepare(int format, boolean bottomUp) {
        mix.prepare(VK_FORMAT_A2B10G10R10_UNORM_PACK32, bottomUp);
        apply.prepare(format, bottomUp);
    }

    void beginFrame() {
        last.beginFrame();
    }

    /** {@code clip} with everything a part of a pixel off, by another part in each frame. */
    Matrix4f next(Matrix4f clip, int width, int height) {
        return off(clip, step++, width, height);
    }

    static Matrix4f off(Matrix4f clip, int step, int width, int height) {
        float[] units = UpscaleJitter.clipUnits(UpscaleJitter.offset(step, STEPS), width, height);
        return new Matrix4f().m30(units[0]).m31(units[1]).mul(clip);
    }

    static void write(long to, Matrix4f back, int width, int height, boolean bottomUp, float kept) {
        back.getToAddress(to);
        LodFrameValues.writePixel(to + 64, width, height, bottomUp);
        MemoryUtil.memPutFloat(to + 72, kept);
        MemoryUtil.memPutFloat(to + 76, SHARPNESS);
    }

    /** Smooths the LODs in {@code world}, with no render pass open; {@code clip} is what {@link #next} was given. */
    void draw(VulkanImage world, VulkanImage depth, Matrix4f clip, Vec3 camera, boolean bottomUp) {
        if (smoothed == null || smoothed.width != world.width || smoothed.height != world.height) {
            rest();
            smoothed = image(world.width, world.height);
            before = image(world.width, world.height);
        }
        VulkanImage newest = smoothed;
        smoothed = before;
        before = newest;
        int index = Renderer.getCurrentFrame();
        while (values.size() <= index) values.add(new GrownBuffer(false));
        GrownBuffer slot = values.get(index);
        slot.ensure(BYTES);
        write(slot.address(), last.back(clip, camera), world.width, world.height, bottomUp, last.kept(bottomUp));
        mix.draw(smoothed, bottomUp, slot.buffer(), world, depth, before);
        apply.draw(world, bottomUp, slot.buffer(), smoothed);
        last.drew(clip, camera, bottomUp);
    }

    private static VulkanImage image(int width, int height) {
        return VulkanImage.builder(width, height).setFormat(VK_FORMAT_A2B10G10R10_UNORM_PACK32)
                .setUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT).setLinearFiltering(true)
                .setClamp(true).createVulkanImage();
    }

    /** Gives the images back; {@link #draw} makes others. */
    void rest() {
        if (smoothed != null) smoothed.free();
        if (before != null) before.free();
        smoothed = null;
        before = null;
        last.forget();
    }
}
