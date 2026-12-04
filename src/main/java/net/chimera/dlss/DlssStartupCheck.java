// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraRenderer;
import net.neoforged.fml.loading.FMLPaths;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.vkEnumerateInstanceExtensionProperties;

/**
 * {@code -Dchimera.dlssCheck}: NGX on VulkanMod's device, run once after VulkanMod starts, and logged. Nothing is
 * drawn with it, and without the flag nothing changes. nvngx_dlss.dll goes in the game folder's chimera/dlss.
 */
public final class DlssStartupCheck {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final boolean ENABLED = ChimeraRenderer.debugFlag("chimera.dlssCheck");

    private static final DlssSelfTest.Commands IMMEDIATE = new DlssSelfTest.Commands() {
        @Override
        public VkCommandBuffer begin() {
            return Vulkan.beginImmediateCmd();
        }

        @Override
        public void submitAndWait() {
            Vulkan.endImmediateCmd();
        }
    };

    private static NgxCore core;
    private static Ngx.Setup setup;

    private DlssStartupCheck() {}

    /** The instance extensions NGX asks for that the loader offers; none when the check is off or NGX is missing. */
    public static List<String> instanceExtensions() {
        if (!ENABLED) return List.of();
        try {
            Path folder = Files.createDirectories(FMLPaths.GAMEDIR.get().resolve("chimera").resolve("dlss"));
            setup = new Ngx.Setup(ChimeraMod.version(), folder, List.of(folder));
            core = NgxCore.load();
            List<String> asked = Ngx.instanceExtensions(core, setup);
            Set<String> offered = offeredInstanceExtensions();
            LOGGER.info("[chimera] dlss: NGX core {}, instance extensions {}", core.path, asked);
            return asked.stream().filter(offered::contains).toList();
        } catch (RuntimeException | IOException failure) {
            LOGGER.warn("[chimera] dlss: no NGX: {}", failure.toString());
            core = null;
            return List.of();
        }
    }

    /** The device extensions NGX asks for on {@code physical}; none once NGX is missing. */
    public static List<String> deviceExtensions(VkPhysicalDevice physical) {
        if (core == null) return List.of();
        try {
            List<String> asked = Ngx.deviceExtensions(core, physical, setup);
            LOGGER.info("[chimera] dlss: device extensions {}", asked);
            return asked;
        } catch (RuntimeException failure) {
            String hint = Ngx.renderDocLayer()
                    ? " (RenderDoc's Vulkan layer is on, and NGX fails under it)" : "";
            LOGGER.warn("[chimera] dlss: no NGX device extensions: {}{}", failure.toString(), hint);
            core = null;
            return List.of();
        }
    }

    /** NGX on VulkanMod's device: DLSS support, render sizes for the window, one self-test upscale, shutdown. */
    public static void run() {
        if (core == null) return;
        VkExtent2D extent = Vulkan.getSwapChain().getExtent();
        int width = extent.width();
        int height = extent.height();
        try (Ngx ngx = Ngx.init(core, Vulkan.getVkDevice(), setup)) {
            Ngx.Support support = ngx.support();
            LOGGER.info("[chimera] dlss: NGX up, parameter layout {}, {}", ngx.layout.name(), support);
            if (!support.available()) return;
            for (Ngx.Quality quality : Ngx.Quality.values()) {
                LOGGER.info("[chimera] dlss: {} for {}x{} renders {}", quality, width, height,
                        ngx.renderSize(width, height, quality));
            }
            float[] centre = DlssSelfTest.run(ngx, IMMEDIATE, width, height, Ngx.Quality.PERFORMANCE);
            LOGGER.info("[chimera] dlss: self-test centre {}, expected {}", Arrays.toString(centre),
                    Arrays.toString(DlssSelfTest.COLOUR));
        } catch (RuntimeException failure) {
            LOGGER.error("[chimera] dlss: check failed", failure);
        }
    }

    private static Set<String> offeredInstanceExtensions() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            vkEnumerateInstanceExtensionProperties((String) null, count, null);
            VkExtensionProperties.Buffer properties = VkExtensionProperties.malloc(count.get(0), stack);
            vkEnumerateInstanceExtensionProperties((String) null, count, properties);
            Set<String> names = new HashSet<>();
            for (VkExtensionProperties extension : properties) names.add(extension.extensionNameString());
            return names;
        }
    }
}
