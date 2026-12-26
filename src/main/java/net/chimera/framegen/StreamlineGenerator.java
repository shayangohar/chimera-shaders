// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.framebuffer.SwapChain;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/** NVIDIA DLSS Frame Generation through Streamline, on a device Streamline made; also where Reflex runs alone. */
final class StreamlineGenerator implements FrameGenerator {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** sl::DLSSGStatus::eFailResolutionTooLow: no fault, the window is under Streamline's least size. */
    private static final int TOO_SMALL = 1;
    /** Presents in a row a bad status may last before it counts as a failure, as one-offs do come. */
    static final int STATUS_PATIENCE = 30;
    /** sl::DLSSGStatus bits. */
    private static final String[] STATUS = {"the window is too small", "Reflex isn't running",
            "the HDR format isn't supported", "the camera constants are invalid",
            "the back buffer index wasn't asked for"};

    private final Streamline streamline;
    private final long device;
    private final GenerationSwapchain.Calls calls;
    private final GenerationSwapchain swapchain = new GenerationSwapchain();
    /** The game's frames through Streamline, which takes every swapchain call on its device. */
    private final GenerationFrames frames;
    /** The last present's sl::DLSSGStatus, and the presents in a row with a bad one. */
    private int status;
    private int badStatus;
    /** Whether Streamline found the window too small to generate for; a new swapchain may fit. */
    private boolean tooSmall;

    /** On {@code device}; {@code generates} where its GPU makes frames, and not where only Reflex runs. */
    StreamlineGenerator(Streamline active, long device, boolean generates) {
        this.streamline = active;
        this.device = device;
        GenerationFrames game = new GenerationFrames(active);
        frames = game;
        calls = new GenerationSwapchain.Calls() {
            @Override
            public int create(long info, long swapchainOut) {
                return active.createSwapchain(device, info, swapchainOut);
            }

            @Override
            public void destroy(long swapchain) {
                active.destroySwapchain(device, swapchain);
            }

            @Override
            public void stop() {
                if (game.generating() == 0) return;
                game.stop();
                // the frames Streamline still holds go out before the swapchain changes
                active.deviceWaitIdle(device);
            }

            @Override
            public int setLoaded(boolean loaded) {
                // a GPU that generates no frames has no plugin to load or unload
                if (!generates) return Streamline.OK;
                // unloaded for good: what generation kept through its pauses goes too
                if (!loaded) active.freeResources();
                return active.setLoaded(Streamline.FRAME_GENERATION, loaded);
            }
        };
    }

    /** Asks how many frames the GPU generates, once its plugin is on the device. */
    void learnMax() {
        frames.learnMax();
    }

    @Override
    public FrameGenerationMethod method() {
        return FrameGenerationMethod.DLSS;
    }

    @Override
    public int createSwapchain(VkSwapchainCreateInfoKHR createInfo, long swapchainOut, boolean generating) {
        tooSmall = false;
        int result = swapchain.create(calls, createInfo, swapchainOut, generating);
        LOGGER.debug("[chimera] frame generation: swapchain made, plugin {}",
                swapchain.loaded() ? "loaded" : "unloaded");
        return result;
    }

    @Override
    public boolean ready() {
        return swapchain.loaded();
    }

    @Override
    public void destroySwapchain(long destroyed) {
        swapchain.destroy(calls, destroyed);
    }

    @Override
    public int swapchainImages(long swapchain, long countOut, long imagesOut) {
        return streamline.swapchainImages(device, swapchain, countOut, imagesOut);
    }

    @Override
    public int acquire(long swapchain, long timeout, long semaphore, long fence, long indexOut) {
        return streamline.acquireNextImage(device, swapchain, timeout, semaphore, fence, indexOut);
    }

    /** Streamline first flushes the frames it still holds. */
    @Override
    public int waitIdle() {
        return streamline.deviceWaitIdle(device);
    }

    @Override
    public int presentLayout() {
        return KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    }

    /** Reflex's wait, then the simulation. */
    @Override
    public void frameStart() {
        frames.start();
    }

    /** The game's ticks are done and its drawing starts. */
    void renderStart() {
        frames.renderStart();
    }

    @Override
    public boolean wantsInputs() {
        return frames.wantsInputs();
    }

    @Override
    public String inputs(VkCommandBuffer command, FrameInputs frameInputs) {
        int result = frames.inputs(command.address(), frameInputs.camera(), List.of(
                new Streamline.Tag(Streamline.BUFFER_DEPTH, frameInputs.depth()),
                new Streamline.Tag(Streamline.BUFFER_MOTION_VECTORS, frameInputs.motion()),
                new Streamline.Tag(Streamline.BUFFER_HUDLESS_COLOUR, frameInputs.colour())));
        return result == Streamline.OK ? null : Streamline.result(result) + lastError();
    }

    /** The interface's opacity for the frame whose inputs went earlier; throws when it isn't taken. */
    void interfaceMask(VkCommandBuffer command, FrameInputs.Image mask) {
        int result = frames.tagLate(command.address(), new Streamline.Tag(Streamline.BUFFER_UI_ALPHA, mask));
        if (result != Streamline.OK) throw new IllegalStateException(Streamline.result(result) + lastError());
    }

    @Override
    public String beforePresent(int wanted) {
        int options = frames.beforePresent(wanted);
        return options == Streamline.OK ? null : Streamline.result(options) + lastError();
    }

    @Override
    public int present(long queue, long presentInfo) {
        return streamline.present(queue, presentInfo);
    }

    @Override
    public String afterPresent() {
        status = frames.afterPresent();
        return followStatus(status);
    }

    /** Streamline's status after a present: a window too small pauses generation, a fault that lasts fails it. */
    private String followStatus(int status) {
        if ((status & TOO_SMALL) != 0 && !tooSmall) {
            tooSmall = true;
            LOGGER.debug("[chimera] frame generation: the window is too small");
        }
        // a frame without generation has no status, and says nothing of the ones with
        if (frames.generating() > 0) badStatus = (status & ~TOO_SMALL) == 0 ? 0 : badStatus + 1;
        return badStatus >= STATUS_PATIENCE ? status(status & ~TOO_SMALL) : null;
    }

    /** sl::DLSSGStatus in words. */
    static String status(int bits) {
        StringBuilder words = new StringBuilder();
        for (int bit = 0; bit < Integer.SIZE; bit++) {
            if ((bits & 1 << bit) == 0) continue;
            if (!words.isEmpty()) words.append(", ");
            words.append(bit < STATUS.length ? STATUS[bit] : "status bit " + bit);
        }
        return words.toString();
    }

    @Override
    public int generating() {
        return frames.generating();
    }

    @Override
    public int shown() {
        return frames.shown();
    }

    @Override
    public boolean showsGenerated() {
        return status == 0 && frames.shown() > 1;
    }

    @Override
    public String blocked() {
        if (tooSmall) return "window too small";
        SwapChain host = Vulkan.getSwapChain();
        return host != null && host.isVsync() ? "VSync on" : null;
    }

    /** The most frames it generates for each drawn one, and whether the GPU has said so. */
    int maxGenerated() {
        return frames.maxGenerated();
    }

    boolean maxKnown() {
        return frames.maxKnown();
    }

    @Override
    public void stop() {
        calls.stop();
    }

    static String lastError() {
        String error = StreamlineLog.INSTANCE.lastError();
        return error == null ? "" : " (" + error + ")";
    }
}
