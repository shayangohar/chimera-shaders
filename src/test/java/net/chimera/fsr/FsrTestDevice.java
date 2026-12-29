// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.render.ChimeraDevice;
import net.chimera.render.ComputeDerivatives;
import net.chimera.render.DeviceFeatureChain;
import net.chimera.render.DriverRefusals;
import net.chimera.render.GraphicsCard;
import net.chimera.render.OptionalPart;
import net.chimera.testing.HeadlessVulkan;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2;

/**
 * A headless device with the features the game's has and AMD's libraries loaded on it, for a test that runs with
 * {@code -Pchimera.gpu=true} and {@code -Pchimera.fsr.dir=<AMD's FSR SDK>}; skips the test otherwise.
 */
final class FsrTestDevice implements AutoCloseable {
    final HeadlessVulkan.Device gpu;
    final FsrApi api;
    final FsrApi.Version version;

    FsrTestDevice(String name) {
        this(name, List.of(), FsrTestDevice::extensions, HeadlessVulkan.Creation.PLAIN);
    }

    /** Made {@code through} an interposer, with the extensions it wants. */
    FsrTestDevice(String name, List<String> instanceExtensions,
            Function<VkPhysicalDevice, List<String>> deviceExtensions, HeadlessVulkan.Creation through) {
        HeadlessVulkan.assumeEnabled();
        Path libraries = sdk().resolve("signedbin");
        gpu = new HeadlessVulkan.Device(name, VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, instanceExtensions,
                deviceExtensions,
                new HeadlessVulkan.Creation() {
                    @Override
                    public int createInstance(VkInstanceCreateInfo create, PointerBuffer out) {
                        return through.createInstance(create, out);
                    }

                    @Override
                    public int enumeratePhysicalDevices(VkInstance instance, IntBuffer count, PointerBuffer devices) {
                        return through.enumeratePhysicalDevices(instance, count, devices);
                    }

                    @Override
                    public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
                        try (MemoryStack stack = MemoryStack.stackPush()) {
                            enableAsTheGameDoes(physical, create, stack);
                            return through.createDevice(physical, create, out);
                        }
                    }
                });
        try {
            api = FsrApi.load(libraries, FsrLibraries.ALL, FsrApi.Device.of(gpu.device()));
            version = Fsr.choose(api.versions(), FsrVersion.AUTO, Fsr4Device.missing().isEmpty());
        } catch (IOException failure) {
            gpu.close();
            throw new UncheckedIOException(failure);
        } catch (RuntimeException | Error failure) {
            gpu.close();
            throw failure;
        }
    }

    /** The folder of {@code -Pchimera.fsr.dir}, which holds AMD's headers and signedbin. */
    static Path sdk() {
        String folder = System.getProperty("chimera.fsr.dir", "");
        assumeTrue(!folder.isEmpty(), "FSR runs with -Pchimera.fsr.dir=<AMD's FSR SDK>");
        return Path.of(folder);
    }

    /** Puts AMD's frame generation in the process, where its loader finds it; skips the test without it. */
    static void loadFrames() {
        Path library = sdk().resolve("framegeneration").resolve("amd_fidelityfx_framegeneration_vk.dll");
        assumeTrue(Files.exists(library), "AMD's frame generation library is in framegeneration");
        apiCreateLibrary(library.toString());
    }

    static List<String> extensions(VkPhysicalDevice physical) {
        return ComputeDerivatives.wanted(physical) ? List.of(ComputeDerivatives.EXTENSION) : List.of();
    }

    /** The features ChimeraDeviceFeaturesMixin turns on, less dynamic rendering, and no more, on {@code stack}. */
    static void enableAsTheGameDoes(VkPhysicalDevice physical, VkDeviceCreateInfo create, MemoryStack stack) {
        VkPhysicalDeviceVulkan12Features offered12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
        VkPhysicalDeviceVulkan11Features offered11 = VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default()
                .pNext(offered12.address());
        VkPhysicalDeviceFeatures2 offered = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default()
                .pNext(offered11.address());
        vkGetPhysicalDeviceFeatures2(physical, offered);
        VkPhysicalDeviceFeatures core = VkPhysicalDeviceFeatures.calloc(stack);
        ChimeraDevice.CORE_FEATURES.stream().filter(feature -> feature.read().test(offered.features()))
                .forEach(feature -> feature.write().accept(core, true));
        VkPhysicalDeviceVulkan11Features vulkan11 = VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default();
        ChimeraDevice.VULKAN11_FEATURES.stream().filter(feature -> feature.read().test(offered11))
                .forEach(feature -> feature.write().accept(vulkan11, true));
        create.pEnabledFeatures(core).pNext(vulkan11);
        DeviceFeatureChain.apply(create, stack, ChimeraDevice.VULKAN12_FEATURES.stream()
                .filter(feature -> feature.read().test(offered12)).map(ChimeraDevice.Feature::name).toList(),
                false, false);
        if (ComputeDerivatives.wanted(physical)) ComputeDerivatives.enable(create, stack);
        Fsr4Device.enable(physical, create, new OptionalPart(new DriverRefusals(refusals()),
                GraphicsCard.of(physical)), true, Fsr4Device.Ask.ALWAYS, stack);
    }

    /** A test's driver starts with a clean slate and leaves none. */
    private static Path refusals() {
        try {
            Path folder = Files.createTempDirectory("chimera-fsr");
            folder.toFile().deleteOnExit();
            Path file = folder.resolve("part.refused");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public void close() {
        gpu.close();
    }
}
