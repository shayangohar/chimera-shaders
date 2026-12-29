// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.dlss.DlssFeature;
import net.chimera.dlss.Ngx;
import net.chimera.dlss.NgxCore;
import net.chimera.testing.GpuImage;
import net.chimera.upscale.UpscaleFrame;
import net.chimera.upscale.UpscalePass;
import net.chimera.upscale.UpscaleQuality;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK10.*;

/** Frame Generation on a real swapchain, apart from Minecraft: Streamline presents frames the test never drew. */
class FrameGenerationWindowTest {
    private static final int FRAMES = 240;
    /** A game's frame takes a while; frames a millisecond apart leave no room for generated ones. */
    private static final int FRAME_MILLIS = 10;
    private static final int BAR = 32;
    private static final int TRANSFER = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
            | VK_IMAGE_USAGE_SAMPLED_BIT;

    @Test
    void streamlinePresentsGeneratedFrames(@TempDir Path logs) throws IOException, InterruptedException {
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs)) {
            assumeSupported(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                new Run(window).generates(scene, FRAMES, 1);
            }
        } finally {
            keepLog(logs, "streamline-window-test.log");
        }
        assertNoErrors("streamline-window-test.log");
    }

    /** What a resize, the setting and a menu do: a new swapchain, the plugin unloaded and loaded, more frames. */
    @Test
    void generationFollowsTheSwapchainAndTheSetting(@TempDir Path logs) throws IOException, InterruptedException {
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs)) {
            assumeSupported(window);
            Run run = new Run(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                run.generates(scene, 90, 1);
                // a resize: VulkanMod makes the new swapchain from the old one, then destroys the old
                window.createSwapchain(true);
                run.generates(scene, 90, 1);
                // three generated frames for each drawn one
                run.generates(scene, 90, 3);
                // a menu: frames without inputs, where generation pauses, then the world again
                run.presentsPlainly(scene, 30);
                run.generates(scene, 60, 1);
                // the setting off: the plugin unloads between its swapchain's end and a plain one's making
                window.createSwapchain(false);
                run.presentsPlainly(scene, 30);
                window.createSwapchain(true);
                run.generates(scene, 90, 1);
            }
        } finally {
            keepLog(logs, "streamline-swapchain-window-test.log");
        }
        assertNoErrors("streamline-swapchain-window-test.log");
    }

    /** Streamline takes the interface's mask beside the other inputs, and goes on without it when it stops. */
    @Test
    void theInterfaceMaskGoesWithAFrame(@TempDir Path logs) throws IOException, InterruptedException {
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs)) {
            assumeSupported(window);
            Run run = new Run(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                run.masked = true;
                run.generates(scene, 90, 1);
                run.masked = false;
                run.generates(scene, 60, 1);
            }
        } finally {
            keepLog(logs, "streamline-mask-window-test.log");
        }
        assertNoErrors("streamline-mask-window-test.log");
    }

    /**
     * A game started with Reflex on and Frame Generation off: the plugin unloads before the first swapchain, Reflex
     * runs alone, and Frame Generation then turns on and off again without a restart.
     */
    @Test
    void reflexRunsAloneFromTheStart(@TempDir Path logs) throws IOException, InterruptedException {
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs, false)) {
            assumeSupported(window);
            Streamline streamline = window.streamline;
            assertEquals(Streamline.OK, streamline.supported(Streamline.REFLEX, window.gpu.physical()),
                    "Reflex on this GPU");
            assertEquals(List.of(), streamline.missingReflexFunctions());
            assertTrue(window.frames.maxKnown(), "Streamline says what the GPU generates before any frame does");
            Run run = new Run(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                run.presentsPlainly(scene, 90);
                assertEquals(Streamline.OK, streamline.reflexMode(Streamline.REFLEX_BOOST), "Reflex boost");
                run.presentsPlainly(scene, 30);
                window.createSwapchain(true);
                run.generates(scene, 90, 1);
                window.createSwapchain(false);
                assertEquals(Streamline.OK, streamline.reflexMode(Streamline.REFLEX_LOW_LATENCY));
                run.presentsPlainly(scene, 30);
            }
        } finally {
            keepLog(logs, "streamline-reflex-window-test.log");
        }
        assertNoErrors("streamline-reflex-window-test.log");
    }

    /** A game that only kept Streamline ready: all off through a resize, then on and off twice as a player does it. */
    @Test
    void whatIsKeptReadyTurnsOnLater(@TempDir Path logs) throws IOException, InterruptedException {
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs, false)) {
            assumeSupported(window);
            Run run = new Run(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                ok("Reflex off", window.streamline.reflexMode(Streamline.REFLEX_OFF));
                run.presentsPlainly(scene, 60);
                window.createSwapchain(false);
                run.presentsPlainly(scene, 30);
                for (int turn = 0; turn < 2; turn++) {
                    ok("Reflex on", window.streamline.reflexMode(Streamline.REFLEX_LOW_LATENCY));
                    window.createSwapchain(true);
                    run.generates(scene, 90, 1);
                    ok("Reflex off", window.streamline.reflexMode(Streamline.REFLEX_OFF));
                    window.createSwapchain(false);
                    run.presentsPlainly(scene, 30);
                }
            }
        } finally {
            keepLog(logs, "streamline-kept-ready-window-test.log");
        }
        assertNoErrors("streamline-kept-ready-window-test.log");
    }

    /**
     * What the window does to frames that generate: a dragged resize, which the game hears of afterwards, a fullscreen
     * change and return, which the game stops generation for first, then a minimise. Each ends in a new swapchain.
     */
    @Test
    void generationSurvivesTheWindowChanging(@TempDir Path logs) throws IOException, InterruptedException {
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs)) {
            assumeSupported(window);
            Run run = new Run(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                run.generates(scene, 90, 1);
            }
            window.resize(window.width * 3 / 4, window.height * 3 / 4);
            window.createSwapchain(true);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                run.generates(scene, 90, 1);
            }
            for (boolean fullscreen : new boolean[]{true, false}) {
                window.stopGeneration();
                window.fullscreen(fullscreen);
                window.createSwapchain(true);
                try (Scene scene = new Scene(window, window.width, window.height, null)) {
                    run.generates(scene, 90, 1);
                }
            }
            window.minimise();
            window.createSwapchain(true);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                run.generates(scene, 90, 1);
            }
        } finally {
            keepLog(logs, "streamline-changes-window-test.log");
        }
        assertNoErrors("streamline-changes-window-test.log");
    }

    /**
     * Chimera's own NGX upscales on the device Streamline started NGX on, each frame, while frames generate: turned
     * on after frames already generate, as a player turns DLSS on, and off again without ending them.
     */
    @Test
    void superResolutionRunsBesideFrameGeneration(@TempDir Path logs) throws IOException, InterruptedException {
        superResolutionBeside(logs, true, "streamline-dlss-window-test.log");
    }

    /**
     * The same in a game started with Frame Generation off, as with Reflex alone: the plugin unloads before
     * Chimera's NGX starts, which must still find Streamline's, and Frame Generation then turns on beside DLSS.
     */
    @Test
    void superResolutionRunsBesideFrameGenerationTurnedOnLater(@TempDir Path logs)
            throws IOException, InterruptedException {
        superResolutionBeside(logs, false, "streamline-dlss-later-window-test.log");
    }

    private static void superResolutionBeside(Path logs, boolean fromStart, String log)
            throws IOException, InterruptedException {
        String folder = System.getProperty("chimera.dlss.dir", "");
        assumeTrue(!folder.isEmpty(), "DLSS runs with -Pchimera.dlss.dir=<folder holding nvngx_dlss.dll>");
        NgxCore core = NgxCore.load();
        Ngx.Setup setup = new Ngx.Setup("test", logs, List.of(Path.of(folder)));
        try (StreamlineWindow window = new StreamlineWindow("Chimera Frame Generation test", logs,
                () -> Ngx.instanceExtensions(core, setup), physical -> Ngx.deviceExtensions(core, physical, setup),
                fromStart)) {
            assumeSupported(window);
            Run run = new Run(window);
            try (Scene scene = new Scene(window, window.width, window.height, null)) {
                if (fromStart) {
                    run.generates(scene, 60, 1);
                } else {
                    run.presentsPlainly(scene, 30);
                }
            }
            Ngx ngx = Ngx.init(core, window.gpu.device(), setup, true);
            try {
                assertFalse(ngx.owned(), "Streamline started NGX on the device, and shuts it down");
                if (!fromStart) window.createSwapchain(true);
                assertTrue(ngx.support().available(), "DLSS unavailable beside Streamline: " + ngx.support());
                int renderWidth = window.width / 2;
                int renderHeight = window.height / 2;
                DlssFeature dlss = DlssFeature.create(ngx, window.gpu.begin(), renderWidth, renderHeight,
                        window.width, window.height, UpscaleQuality.PERFORMANCE, Ngx.Preset.AUTO,
                        DlssFeature.DISPLAY_READY);
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    window.gpu.submitAndWait(stack);
                }
                try (Scene scene = new Scene(window, renderWidth, renderHeight, dlss)) {
                    run.generates(scene, FRAMES, 1);
                } finally {
                    dlss.close();
                }
                // Chimera's NGX closes, as after a DLSS failure; Streamline's features live on
                ngx.close();
                try (Scene scene = new Scene(window, window.width, window.height, null)) {
                    run.generates(scene, 90, 1);
                }
            } finally {
                ngx.close();
            }
        } finally {
            keepLog(logs, log);
        }
        assertNoErrors(log);
    }

    private static void assumeSupported(StreamlineWindow window) {
        Streamline streamline = window.streamline;
        assumeTrue(window.supported == Streamline.OK, "Frame Generation can't run here: "
                + Streamline.result(window.supported) + ", needing driver "
                + streamline.driverRequired(Streamline.FRAME_GENERATION));
        assertEquals(Streamline.OK, streamline.reflexMode(Streamline.REFLEX_LOW_LATENCY), "Reflex options");
    }

    /** A game's frames through one window, run by the class that runs them in the game. */
    private static final class Run {
        private final StreamlineWindow window;
        private final GenerationFrames frames;
        private boolean focused = true;
        /** Whether each frame with inputs also gets the interface's mask. */
        boolean masked;

        Run(StreamlineWindow window) {
            this.window = window;
            this.frames = window.frames;
        }

        /** Runs {@code count} frames with Frame Generation on, and checks most came with {@code generated} more. */
        void generates(Scene scene, int count, int generated) throws InterruptedException {
            int full = 0;
            int status = 0;
            for (int frame = 0; frame < count; frame++) {
                status = frame(scene, frame == 0, generated);
                if (frames.shown() == generated + 1) full++;
            }
            // Frame Generation runs only in the focused window, which a person at the desk can take away
            assumeTrue(focused, "the test window lost the focus");
            System.out.println("Frame Generation: " + full + " of " + count + " frames came with " + generated
                    + " generated");
            assertEquals(0, status, "Frame Generation status after " + count + " frames");
            assertTrue(full > count / 2, "frames with " + generated + " generated: " + full + " of " + count);
        }

        /** Runs {@code count} frames without inputs, as a menu's or an unloaded plugin's: nothing generates. */
        void presentsPlainly(Scene scene, int count) throws InterruptedException {
            for (int frame = 0; frame < count; frame++) {
                frame(scene, true, 0);
                assertEquals(1, frames.shown(), "a frame without inputs comes alone");
            }
        }

        /**
         * One frame as the game runs it: the wait, the ticks, the draw, the inputs, the present. With
         * {@code generated} zero the game hands over no inputs, as under a menu or with the plugin unloaded.
         */
        private int frame(Scene scene, boolean reset, int generated) throws InterruptedException {
            frames.start();
            Thread.sleep(FRAME_MILLIS);
            frames.renderStart();
            VkCommandBuffer command = window.beginFrame();
            scene.draw(command);
            if (generated > 0) {
                ok("inputs", frames.inputs(command.address(), scene.constants(reset), scene.tags()));
                if (masked) ok("mask", frames.tagLate(command.address(), scene.mask()));
            }
            window.submit();
            ok("options", frames.beforePresent(generated));
            assertEquals(VK_SUCCESS, window.present(), "present");
            focused &= window.focused();
            return frames.afterPresent();
        }
    }

    /** Streamline's own log of the run holds no error: its counters stay fine while its features fail. */
    private static void assertNoErrors(String name) throws IOException {
        Path log = Path.of("build", name);
        if (!Files.exists(log)) return;
        List<String> errors = Files.readAllLines(log, StandardCharsets.ISO_8859_1).stream()
                .filter(line -> line.contains("][error]")).toList();
        assertTrue(errors.isEmpty(), errors.size() + " errors in Streamline's log, first: "
                + (errors.isEmpty() ? "" : errors.get(0)));
    }

    private static void keepLog(Path logs, String name) throws IOException {
        Path log = logs.resolve("sl.log");
        if (Files.exists(log)) Files.copy(log, Path.of("build", name), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void ok(String step, int result) {
        assertEquals(Streamline.OK, result, step + ": " + Streamline.result(result));
    }

    /**
     * A bar crossing a plain screen at a fixed depth, with the camera still, drawn at a render size and, with
     * {@code dlss}, upscaled to the window by it.
     */
    private static final class Scene implements AutoCloseable {
        private final StreamlineWindow window;
        private final DlssFeature dlss;
        private final GpuImage colour;
        private final GpuImage depth;
        private final GpuImage motion;
        private final GpuImage bar;
        /** Where the interface is: nowhere, in a frame without one. */
        private final GpuImage mask;
        /** The frame at window size: DLSS's output, or the colour itself. */
        private final GpuImage shown;
        private boolean prepared;
        private int drawn;

        Scene(StreamlineWindow window, int width, int height, DlssFeature dlss) {
            this.window = window;
            this.dlss = dlss;
            this.colour = window.image(window.format, width, height, TRANSFER, VK_IMAGE_ASPECT_COLOR_BIT);
            this.depth = window.image(VK_FORMAT_D32_SFLOAT, width, height,
                    TRANSFER | VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
            this.motion = window.image(VK_FORMAT_R16G16_SFLOAT, width, height, TRANSFER,
                    VK_IMAGE_ASPECT_COLOR_BIT);
            this.bar = window.image(window.format, BAR, BAR, TRANSFER, VK_IMAGE_ASPECT_COLOR_BIT);
            this.mask = window.image(VK_FORMAT_R16_SFLOAT, window.width, window.height, TRANSFER,
                    VK_IMAGE_ASPECT_COLOR_BIT);
            this.shown = dlss == null ? colour : window.image(VK_FORMAT_R8G8B8A8_UNORM, window.width,
                    window.height, TRANSFER | VK_IMAGE_USAGE_STORAGE_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
        }

        /** The frame before any interface, copied onto the acquired swapchain image. */
        void draw(VkCommandBuffer command) {
            int frame = drawn++;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                boolean first = !prepared;
                if (first) prepare(stack, command);
                clear(stack, command, colour, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0.1F, 0.2F, 0.4F);
                int left = frame * 3 % (colour.width - BAR);
                int top = colour.height / 2;
                vkCmdBlitImage(command, bar.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, colour.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VkImageBlit.calloc(1, stack)
                                .srcSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                                .srcOffsets(1, offset -> offset.set(BAR, BAR, 1))
                                .dstSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                                .dstOffsets(0, offset -> offset.set(left, top, 0))
                                .dstOffsets(1, offset -> offset.set(left + BAR, top + BAR, 1)), VK_FILTER_NEAREST);
                colour.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                if (dlss != null) {
                    UpscalePass.record(command, dlss, new UpscaleFrame(dlssImage(colour), dlssImage(depth),
                            dlssImage(motion), dlssImage(shown), 0, 0, 1, 1, first, 0, null),
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                }
                shown.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                long target = window.images.get(window.image);
                swapchainLayout(stack, command, target, VK_IMAGE_LAYOUT_UNDEFINED,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                if (shown.format == window.format) {
                    vkCmdCopyImage(command, shown.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target,
                            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VkImageCopy.calloc(1, stack)
                                    .srcSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                            .layerCount(1))
                                    .dstSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                            .layerCount(1))
                                    .extent(extent -> extent.set(window.width, window.height, 1)));
                } else {
                    vkCmdBlitImage(command, shown.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target,
                            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VkImageBlit.calloc(1, stack)
                                    .srcSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                            .layerCount(1))
                                    .srcOffsets(1, offset -> offset.set(window.width, window.height, 1))
                                    .dstSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                            .layerCount(1))
                                    .dstOffsets(1, offset -> offset.set(window.width, window.height, 1)),
                            VK_FILTER_NEAREST);
                }
                swapchainLayout(stack, command, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
                shown.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        }

        /** The bar, no motion and a middling depth; every image ends sampled. */
        private void prepare(MemoryStack stack, VkCommandBuffer command) {
            prepared = true;
            clear(stack, command, bar, VK_IMAGE_LAYOUT_UNDEFINED, 1.0F, 0.9F, 0.2F);
            bar.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            clear(stack, command, motion, VK_IMAGE_LAYOUT_UNDEFINED, 0, 0, 0);
            motion.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            depth.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdClearDepthStencilImage(command, depth.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearDepthStencilValue.calloc(stack).depth(0.5F), depth.range(stack));
            depth.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            colour.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            clear(stack, command, mask, VK_IMAGE_LAYOUT_UNDEFINED, 0, 0, 0);
            mask.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (shown != colour) {
                shown.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        }

        private static void clear(MemoryStack stack, VkCommandBuffer command, GpuImage image, int from, float red,
                float green, float blue) {
            image.transition(stack, command, from, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdClearColorImage(command, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearColorValue.calloc(stack).float32(0, red).float32(1, green).float32(2, blue)
                            .float32(3, 1.0F), image.range(stack));
        }

        private static void swapchainLayout(MemoryStack stack, VkCommandBuffer command, long image, int from,
                int to) {
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    0, null, null, VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(from)
                            .newLayout(to).srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
                            .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                            .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(image)
                            .subresourceRange(VkImageSubresourceRange.calloc(stack)
                                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1)));
        }

        private static UpscaleFrame.Image dlssImage(GpuImage image) {
            return new UpscaleFrame.Image(image.view, image.image, image.format, image.width, image.height,
                    image.viewAspect);
        }

        /** Depth and motion at the render size, the frame without an interface at the window's. */
        List<Streamline.Tag> tags() {
            return List.of(tag(Streamline.BUFFER_DEPTH, depth, TRANSFER | VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT),
                    tag(Streamline.BUFFER_MOTION_VECTORS, motion, TRANSFER),
                    tag(Streamline.BUFFER_HUDLESS_COLOUR, shown,
                            shown == colour ? TRANSFER : TRANSFER | VK_IMAGE_USAGE_STORAGE_BIT));
        }

        /** The interface's mask, which the game makes once the frame is drawn. */
        Streamline.Tag mask() {
            return tag(Streamline.BUFFER_UI_ALPHA, mask, TRANSFER);
        }

        private static Streamline.Tag tag(int buffer, GpuImage image, int usage) {
            return new Streamline.Tag(buffer, new FrameInputs.Image(image.image, image.view,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, image.format, image.width, image.height, usage));
        }

        /** A still camera looking down -z, as the game hands it over: GL's projection with depth on 0 to 1. */
        FrameInputs.Camera constants(boolean reset) {
            float fov = (float) Math.toRadians(70);
            float aspect = (float) window.width / window.height;
            Matrix4f projection = new Matrix4f().perspective(fov, aspect, 0.05F, 1024.0F, true);
            float[] identity = new Matrix4f().get(new float[16]);
            return new FrameInputs.Camera(projection.get(new float[16]),
                    new Matrix4f(projection).invert().get(new float[16]), identity, identity, 0, 0,
                    1.0F / colour.width, 1.0F / colour.height, new float[] {0, 64, 0}, new float[] {0, 1, 0},
                    new float[] {1, 0, 0}, new float[] {0, 0, -1}, 0.05F, 1024.0F, fov, aspect, reset);
        }

        @Override
        public void close() {
            window.streamline.deviceWaitIdle(window.gpu.device().address());
            if (shown != colour) shown.close();
            colour.close();
            depth.close();
            motion.close();
            bar.close();
            mask.close();
        }
    }
}
