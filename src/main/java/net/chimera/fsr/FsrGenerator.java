// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerator;
import net.chimera.framegen.FrameInputs;
import net.chimera.framegen.GenerationSwapchain;
import net.chimera.render.DeviceFeatureChain;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memPutLong;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;

/**
 * AMD's FSR Frame Generation: its swapchain in the place of Vulkan's while the setting is on, and its generator from
 * the first frame with inputs. FSR 4's generator runs where AMD's library offers it and the device has what it needs,
 * else FSR 3.1's, which runs on any card. What fails here leaves the game its own swapchain.
 */
public final class FsrGenerator implements FrameGenerator {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** A card can hang on the first generated frames; the longest queue has finished one after these. */
    private static final int PROVING_PRESENTS = 10;
    /** The start mark's word for AMD's swapchain. */
    static final String SWAPCHAIN = "swapchain";

    /**
     * What the game gives: its Vulkan once the device stands, the player's version, and the start mark, which hears
     * of each of AMD's parts and its version before that is tried.
     */
    public record Host(Supplier<FsrGame> game, Supplier<FsrVersion> version, BiConsumer<String, String> mark) {}

    /** Loads AMD's library onto the game's device. */
    interface Loader {
        FsrApi load(FsrGame game) throws IOException;
    }

    private final Host host;
    private final Loader loader;
    /** Why FSR 4's isn't among the generators offered, or can't run on this device, for the player; or null. */
    private final Function<List<FsrApi.Version>, String> noFsr4;
    private final FsrQueues queues;
    private final SwapchainCalls calls = new SwapchainCalls();
    private final GenerationSwapchain swapchains = new GenerationSwapchain(false);
    private final FsrFrames frames = new FsrFrames(new FrameCalls());
    private FsrGame game;
    private FsrApi api;
    private List<FsrApi.Version> generators = List.of();
    private List<FsrApi.Version> swapchainVersions = List.of();
    /** Why FSR 4 is off until restart, for the player, once AMD has refused it; else null. */
    private String fsr4Failure;
    /** AMD's swapchain, or null while the game has Vulkan's own. */
    private FsrSwapchain swapchain;
    private FsrFrameContext generator;
    /** The window's Vulkan format. */
    private int format;
    /** Why AMD's swapchain wasn't made last, or null. */
    private String refusal;
    /** What the log last said of the swapchain and of the generator; a resize makes both anew and changes neither. */
    private String saidSwapchain;
    private String saidGenerator;

    FsrGenerator(Host host, Loader loader, Function<List<FsrApi.Version>, String> noFsr4, FsrQueues queues) {
        this.host = host;
        this.loader = loader;
        this.noFsr4 = noFsr4;
        this.queues = queues;
    }

    /**
     * Adds to {@code info} the queues and the semaphores AMD's swapchain needs, or returns null and leaves it as it
     * is where the driver hasn't them. {@code stack} must outlast vkCreateDevice, and AMD's libraries are in
     * {@code folder}.
     */
    public static FsrGenerator prepare(Host host, Path folder, VkPhysicalDevice physical, VkDeviceCreateInfo info,
            long surface, MemoryStack stack) {
        return prepare(host, game -> {
            // the start looked at their sizes alone
            if (!FsrLibraries.findFrames()) throw new IOException("AMD's libraries aren't as AMD made them");
            return FsrApi.load(folder, FsrLibraries.FRAMES, game.library());
        }, physical, info, surface, stack);
    }

    /** Whether the driver has the queues and the semaphores that {@link #prepare} adds to {@code info}. */
    public static boolean fits(VkPhysicalDevice physical, VkDeviceCreateInfo info, long surface) {
        return FsrQueues.pick(physical, info, surface) != null && timelineSemaphores(physical)
                && DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES) != NULL;
    }

    static FsrGenerator prepare(Host host, Loader loader, VkPhysicalDevice physical, VkDeviceCreateInfo info,
            long surface, MemoryStack stack) {
        FsrQueues queues = FsrQueues.pick(physical, info, surface);
        long vulkan12 = DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES);
        if (queues == null || vulkan12 == NULL || !timelineSemaphores(physical)) return null;
        VkPhysicalDeviceVulkan12Features.create(vulkan12).timelineSemaphore(true);
        info.pQueueCreateInfos(queues.with(info.pQueueCreateInfos(), stack));
        return new FsrGenerator(host, loader,
                offered -> fsr4Block(offered, Fsr4Device.stateForFrames(), Fsr4Device.missingForFrames()), queues);
    }

    private static boolean timelineSemaphores(VkPhysicalDevice physical) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceVulkan12Features offered = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
            vkGetPhysicalDeviceFeatures2(physical,
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(offered.address()));
            return offered.timelineSemaphore();
        }
    }

    /** VulkanMod's or AMD's swapchains. */
    private final class SwapchainCalls implements GenerationSwapchain.Calls {
        @Override
        public int create(long createInfo, long swapchainOut) {
            if (swapchains.loaded() && makeSwapchain(VkSwapchainCreateInfoKHR.create(createInfo))) {
                memPutLong(swapchainOut, swapchain.handle());
                return VK_SUCCESS;
            }
            return game.createSwapchain(createInfo, swapchainOut);
        }

        @Override
        public void destroy(long destroyed) {
            if (swapchain != null && swapchain.handle() == destroyed) {
                end();
            } else {
                game.destroySwapchain(destroyed);
            }
        }

        @Override
        public void stop() {
            FsrGenerator.this.stop();
        }

        @Override
        public int setLoaded(boolean loaded) {
            return 0;
        }

        /** AMD's swapchain can't be handed to Vulkan as the old one, and its own resize miscounts dropped images. */
        @Override
        public boolean endsFirst() {
            return true;
        }
    }

    /** AMD's calls for a frame; the generator is made for the sizes of the first frame that has them. */
    private final class FrameCalls implements FsrFrames.Calls {
        @Override
        public void on(FrameInputs inputs, long frame) {
            if (generator != null && !generator.fits(inputs)) dropGenerator(frame - 1);
            if (generator == null) makeGenerator(inputs);
            generator.configure(swapchain.handle(), inputs.colour(), frame);
        }

        @Override
        public void prepare(long command, FrameInputs inputs, long frame) {
            generator.prepare(command, inputs, frame);
        }

        @Override
        public void off(long frame) {
            if (generator != null) generator.configure(swapchain.handle(), null, frame);
        }
    }

    /** Loads AMD's libraries once the device stands, and asks what they offer it. */
    private void open() throws IOException {
        if (api != null) return;
        host.mark().accept(SWAPCHAIN, "library");
        FsrApi loaded = loader.load(game);
        // a generator's structs have no field for its messages, as an upscaler's do
        loaded.hearMessages(FsrFrameContext.EFFECT);
        generators = loaded.versions(FsrFrameContext.CREATE);
        swapchainVersions = loaded.versions(FsrSwapchain.CREATE);
        api = loaded;
    }

    /** Why none of {@code generators} that can run is FSR 4's, for the player; null when one is. */
    static String fsr4Block(List<FsrApi.Version> generators, Fsr4Device.State device, List<String> missing) {
        if (device == Fsr4Device.State.OTHER_CARD) return "FSR 4 Frame Generation needs a Radeon RX 9000 or newer.";
        // on an RX 9000 the library also turns down an older Windows or driver, and doesn't say which
        if (generators.stream().noneMatch(version -> version.major() == 4)) {
            return "AMD's library offers no FSR 4 Frame Generation here. It needs a Radeon RX 9000 or newer, Windows 11"
                    + " and a recent driver.";
        }
        return Fsr.deviceBlock(device, missing);
    }

    /** The version to run of {@code versions}, then FSR 3.1's for where AMD refuses that one. */
    private List<FsrApi.Version> candidates(List<FsrApi.Version> versions) {
        boolean fsr4 = fsr4Unavailable() == null;
        List<FsrApi.Version> candidates = Stream.of(Fsr.choose(versions, host.version().get(), fsr4),
                Fsr.choose(versions, FsrVersion.FSR3, false)).filter(Objects::nonNull).distinct().toList();
        if (candidates.isEmpty()) throw new IllegalStateException("AMD's library offers none of " + versions);
        return candidates;
    }

    /** What {@code make} makes with the first of {@code candidates} AMD doesn't refuse, each marked first. */
    private <T> T firstOf(List<FsrApi.Version> candidates, String what, Function<FsrApi.Version, T> make) {
        for (FsrApi.Version version : candidates.subList(0, candidates.size() - 1)) {
            try {
                host.mark().accept(what, version.name());
                return make.apply(version);
            } catch (FsrApi.Refusal refused) {
                fsr4Failure = "FSR 4 failed. Restart the game to retry.";
                LOGGER.warn("[chimera] AMD FSR Frame Generation: no {} {}, FSR 3.1's instead: {}", what, version,
                        refused.getMessage());
            }
        }
        host.mark().accept(what, candidates.getLast().name());
        return make.apply(candidates.getLast());
    }

    /** Whether the window has AMD's swapchain; a refusal leaves it free for the game's own. */
    private boolean makeSwapchain(VkSwapchainCreateInfoKHR info) {
        try {
            open();
            format = info.imageFormat();
            // last, as whatever failed after it would leave it on the window
            swapchain = firstOf(candidates(swapchainVersions), SWAPCHAIN,
                    version -> FsrSwapchain.create(api, version, game, queues, info));
        } catch (IOException | RuntimeException failure) {
            refusal = failure.getMessage();
            LOGGER.debug("[chimera] fsr: no frame generation swapchain", failure);
        }
        saySwapchain(info);
        return swapchain != null;
    }

    private void saySwapchain(VkSwapchainCreateInfoKHR info) {
        String made = swapchain == null ? "none: " + refusal : swapchain.version() + ", Vulkan format " + format
                + ", present mode " + info.presentMode() + ", " + info.minImageCount() + " images";
        String report;
        try {
            report = report().add("swapchain", made).toString();
        } catch (RuntimeException unknown) {
            // the log alone wants to know
            report = made;
        }
        if (!report.equals(saidSwapchain)) LOGGER.info("[chimera] {}", report);
        saidSwapchain = report;
        LOGGER.debug("[chimera] fsr: a swapchain of {}x{}", info.imageExtent().width(), info.imageExtent().height());
    }

    private void makeGenerator(FrameInputs inputs) {
        frames.unproven();
        generator = firstOf(candidates(generators), "generator",
                version -> FsrFrameContext.create(api, version, inputs, format));
        LOGGER.debug("[chimera] fsr: a generator for {}x{} drawn in a {}x{} window", inputs.depth().width(),
                inputs.depth().height(), inputs.colour().width(), inputs.colour().height());
        String running = generator.running();
        if (!running.equals(saidGenerator)) LOGGER.info("[chimera] AMD FSR Frame Generation runs {}", running);
        saidGenerator = running;
    }

    /** What AMD's library met here and what Chimera made of it. */
    private FsrReport report() {
        FsrReport report = new FsrReport("AMD FSR Frame Generation", game.card())
                .add("device", Fsr4Device.describe()).add("queues", "game family " + game.family() + ", " + queues)
                .add("library", "FSR SDK " + FsrLibraries.VERSION + ", offers generators " + generators
                        + " and swapchains " + swapchainVersions)
                .add("chosen", "Version " + host.version().get());
        return fsr4Unavailable() == null ? report : report.add("no FSR 4", fsr4Unavailable());
    }

    private void dropGenerator(long frame) {
        generator.configure(swapchain.handle(), null, frame);
        settle();
        // the frames on their way still read its images, and AMD's threads are gone with the configuration
        game.waitIdle();
        generator.close();
        generator = null;
    }

    /** Lets AMD show the frames it holds; a refusal must not stop what waits for them. */
    private void settle() {
        if (swapchain == null) return;
        try {
            swapchain.waitForPresents();
        } catch (FsrApi.Refusal refused) {
            LOGGER.debug("[chimera] fsr: the frames still held", refused);
        }
    }

    /** Ends AMD's swapchain in the order AMD gives: generation, the frames still held, its generator, itself. */
    private void end() {
        stop();
        if (generator != null) generator.close();
        generator = null;
        FsrSwapchain ending = swapchain;
        swapchain = null;
        ending.close();
    }

    @Override
    public FrameGenerationMethod method() {
        return FrameGenerationMethod.FSR;
    }

    /** Why FSR 4 can't run here, for the player; null when it can, or before AMD's library was asked. */
    public String fsr4Unavailable() {
        return fsr4Failure != null || api == null ? fsr4Failure : noFsr4.apply(generators);
    }

    /** Why AMD's swapchain wasn't made when it was last wanted. */
    public String refusal() {
        return refusal;
    }

    @Override
    public int createSwapchain(VkSwapchainCreateInfoKHR createInfo, long swapchainOut, boolean generating) {
        game = host.game().get();
        return swapchains.create(calls, createInfo, swapchainOut, generating);
    }

    @Override
    public boolean ready() {
        return swapchain != null;
    }

    @Override
    public void destroySwapchain(long destroyed) {
        swapchains.destroy(calls, destroyed);
    }

    @Override
    public int swapchainImages(long handle, long countOut, long imagesOut) {
        return swapchain != null ? swapchain.images(countOut, imagesOut) : game.images(handle, countOut, imagesOut);
    }

    @Override
    public int acquire(long handle, long timeout, long semaphore, long fence, long indexOut) {
        return swapchain != null ? swapchain.acquire(timeout, semaphore, fence, indexOut)
                : game.acquire(handle, timeout, semaphore, fence, indexOut);
    }

    /**
     * AMD's threads present on a queue of their own, a moment after they say the frame is out, and Vulkan's wait may
     * not run beside that. Only switching generation off ends them; the next frame's inputs bring it back.
     */
    @Override
    public int waitIdle() {
        stop();
        return (game == null ? host.game().get() : game).waitIdle();
    }

    /** AMD's swapchain reads the presented image in a shader. */
    @Override
    public int presentLayout() {
        return swapchain != null ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                : KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    }

    @Override
    public void frameStart() {
        frames.start();
    }

    @Override
    public boolean wantsInputs() {
        return frames.wantsInputs();
    }

    @Override
    public String inputs(VkCommandBuffer command, FrameInputs inputs) {
        return inputs(command.address(), inputs);
    }

    String inputs(long command, FrameInputs inputs) {
        return attempt("the frame's inputs", () -> frames.inputs(command, inputs));
    }

    @Override
    public String beforePresent(int wantedFrames) {
        return attempt("the present", () -> frames.beforePresent(wantedFrames > 0));
    }

    /** Null, or what went wrong in {@code step}. */
    private static String attempt(String step, Runnable call) {
        try {
            call.run();
            return null;
        } catch (RuntimeException failure) {
            LOGGER.debug("[chimera] fsr: {}", step, failure);
            return failure.toString();
        }
    }

    @Override
    public int present(long queue, long presentInfo) {
        return swapchain != null ? swapchain.present(queue, presentInfo) : game.present(queue, presentInfo);
    }

    @Override
    public String afterPresent() {
        frames.afterPresent();
        int refused = generator == null ? 0 : generator.takeRefusal();
        return refused == 0 ? null : "AMD's generator answered " + FsrApi.result(refused);
    }

    @Override
    public int generating() {
        return frames.generating() ? 1 : 0;
    }

    @Override
    public int shown() {
        return 1 + generating();
    }

    @Override
    public boolean showsGenerated() {
        return frames.shown() >= PROVING_PRESENTS;
    }

    @Override
    public String blocked() {
        return Fsr.queueBlock() == null ? null : "render queue too long";
    }

    @Override
    public void stop() {
        attempt("generation's end", frames::stop);
        settle();
    }
}
