// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.dlss.Dlss;
import net.chimera.framegen.FrameGeneration;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.Fsr4Device;
import net.chimera.render.ChimeraDevice;
import net.chimera.render.ComputeDerivatives;
import net.chimera.render.DeviceFeatureChain;
import net.chimera.render.DeviceRequest;
import net.chimera.render.ProvokingVertex;
import net.chimera.shaderpack.PackConfig;
import net.chimera.shaderpack.PackDevice;
import net.vulkanmod.vulkan.device.Device;
import net.vulkanmod.vulkan.device.DeviceManager;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.lwjgl.vulkan.KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2;

/**
 * Enables what Chimera needs on VulkanMod's logical device, each feature and extension where the device offers
 * it, and records the device as the PackDevice pack GLSL compiles for.
 */
@Mixin(value = DeviceManager.class, remap = false)
public abstract class ChimeraDeviceFeaturesMixin {
    private static final Logger LOGGER =
            LoggerFactory.getLogger("chimera");

    /** The Vulkan 1.1 and 1.2 features the device offers, read with its core features. */
    @Unique
    private static final Set<String> chimera$offered = new TreeSet<>();
    /** The features the device is created with, VulkanMod's among them. */
    @Unique
    private static final Set<String> chimera$features = new TreeSet<>();
    /** Whether the device offers bufferDeviceAddress, which NGX needs. */
    @Unique
    private static boolean chimera$offersBufferDeviceAddress;

    @ModifyArg(
            method = "createLogicalDevice",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;pEnabledFeatures("
                            + "Lorg/lwjgl/vulkan/VkPhysicalDeviceFeatures;)"
                            + "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;"),
            index = 0,
            require = 1
    )
    private static VkPhysicalDeviceFeatures chimera$enablePackFeatures(
            VkPhysicalDeviceFeatures enabled
    ) {
        chimera$offered.clear();
        chimera$features.clear();
        Device device = DeviceManager.device;
        VkPhysicalDeviceFeatures available = device == null || device.availableFeatures == null
                ? null : device.availableFeatures.features();
        if (available == null) return enabled;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceVulkan12Features vulkan12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
            VkPhysicalDeviceVulkan11Features vulkan11 = VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default()
                    .pNext(vulkan12.address());
            vkGetPhysicalDeviceFeatures2(DeviceManager.physicalDevice,
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(vulkan11.address()));
            ChimeraDevice.VULKAN11_FEATURES.stream().filter(feature -> feature.read().test(vulkan11))
                    .forEach(feature -> chimera$offered.add(feature.name()));
            ChimeraDevice.VULKAN12_FEATURES.stream().filter(feature -> feature.read().test(vulkan12))
                    .forEach(feature -> chimera$offered.add(feature.name()));
            chimera$offersBufferDeviceAddress = vulkan12.bufferDeviceAddress();
        }
        for (ChimeraDevice.Feature<VkPhysicalDeviceFeatures> feature : ChimeraDevice.CORE_FEATURES) {
            if (feature.read().test(available)) feature.write().accept(enabled, true);
            if (feature.read().test(enabled)) chimera$features.add(feature.name());
        }
        if (enabled.tessellationShader()) chimera$features.add("tessellationShader");
        // VulkanMod's indirect terrain draws carry each section's offset in firstInstance, which needs this
        if (available.drawIndirectFirstInstance()) enabled.drawIndirectFirstInstance(true);
        if (enabled.drawIndirectFirstInstance()) {
            chimera$features.add("drawIndirectFirstInstance");
        } else if (DeviceManager.supportsFastIndirectDraw()) {
            // without fast indirect draw VulkanMod draws terrain directly, where firstInstance needs no feature
            LOGGER.warn("[chimera] no drawIndirectFirstInstance; with Indirect Draw on, terrain may draw out of place");
        }
        // a pack's blend directives and the buffers a program leaves unwritten differ per attachment
        ChimeraDevice.setIndependentBlend(enabled.independentBlend());
        if (!enabled.independentBlend()) {
            LOGGER.warn("[chimera] no independentBlend; a pass with per-attachment blends draws unblended");
        }
        // without it, a program with a .gsh stage fails to build (HostPipelineLayout)
        ChimeraDevice.setGeometryShader(enabled.geometryShader());
        return enabled;
    }

    /**
     * Enables the offered Vulkan 1.1 features on VulkanMod's struct, and records the offered Vulkan
     * 1.2 features and dynamic rendering, which chimera$chainPackFeatures puts on the chain.
     */
    @Redirect(
            method = "createLogicalDevice",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;pNext("
                            + "Lorg/lwjgl/vulkan/VkPhysicalDeviceVulkan11Features;)"
                            + "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;"),
            require = 1
    )
    private static VkDeviceCreateInfo chimera$enableVulkan11(
            VkDeviceCreateInfo info, VkPhysicalDeviceVulkan11Features vulkan11
    ) {
        info.pNext(vulkan11);
        for (ChimeraDevice.Feature<VkPhysicalDeviceVulkan11Features> feature : ChimeraDevice.VULKAN11_FEATURES) {
            if (chimera$offered.contains(feature.name())) feature.write().accept(vulkan11, true);
            if (feature.read().test(vulkan11)) chimera$features.add(feature.name());
        }
        if (vulkan11.shaderDrawParameters()) chimera$features.add("shaderDrawParameters");
        ChimeraDevice.VULKAN12_FEATURES.stream().map(ChimeraDevice.Feature::name)
                .filter(chimera$offered::contains).forEach(chimera$features::add);
        boolean supported = ChimeraDevice.supportsExtension(DeviceManager.physicalDevice,
                VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
        ChimeraDevice.setDynamicRendering(supported);
        if (!supported) {
            LOGGER.error("[chimera] the device lacks {}; shader packs cannot run",
                    VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
        }
        return info;
    }

    /**
     * Chains the offered Vulkan 1.2 features, buffer device address for NGX, dynamic rendering, last-vertex mode
     * and what FSR's shaders need after the host's own structs, then makes the device, through Streamline where
     * Frame Generation runs. Where the driver refuses it, FSR 4's features come off first and then the queues of AMD's
     * Frame Generation. New structs live on the caller's stack frame, which outlasts vkCreateDevice.
     */
    @Redirect(
            method = "createLogicalDevice",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VK10;vkCreateDevice(Lorg/lwjgl/vulkan/VkPhysicalDevice;"
                            + "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;"
                            + "Lorg/lwjgl/PointerBuffer;)I"),
            require = 1
    )
    private static int chimera$createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo info,
            VkAllocationCallbacks allocator, PointerBuffer device) {
        DeviceFeatureChain.apply(info, MemoryStack.stackGet(), chimera$offered, ChimeraDevice.dynamicRendering(),
                Dlss.deviceReady() && chimera$offersBufferDeviceAddress);
        if (ProvokingVertex.last()) ProvokingVertex.enable(info, MemoryStack.stackGet());
        if (ComputeDerivatives.wanted(physical)) ComputeDerivatives.enable(info, MemoryStack.stackGet());
        int result = DeviceRequest.create(info, List.of(
                new DeviceRequest.Part(() -> FrameGeneration.extendDevice(physical, info, MemoryStack.stackGet()),
                        FrameGeneration::deviceRefused),
                new DeviceRequest.Part(() -> Fsr.extendDevice(physical, info, FrameGeneration.startsFsr4(),
                        MemoryStack.stackGet()), Fsr4Device::refused)),
                () -> FrameGeneration.createDevice(physical, info, device));
        if (result == VK_SUCCESS) Fsr.deviceMade();
        return result;
    }

    /**
     * Adds dynamic rendering and the offered pack extensions, and records the PackDevice; a module that needs
     * an extension the device lacks fails its compile.
     */
    @ModifyArg(
            method = "createLogicalDevice",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;ppEnabledExtensionNames("
                            + "Lorg/lwjgl/PointerBuffer;)Lorg/lwjgl/vulkan/VkDeviceCreateInfo;"),
            index = 0,
            require = 1
    )
    private static PointerBuffer chimera$enablePackExtensions(PointerBuffer extensions) {
        Set<String> names = new LinkedHashSet<>();
        for (int index = extensions.position(); index < extensions.limit(); index++) {
            names.add(extensions.getStringUTF8(index));
        }
        List<String> added = new ArrayList<>();
        chimera$add(ChimeraDevice.dynamicRendering(), VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME, names, added);
        for (String pack : PackDevice.PACK_EXTENSIONS) {
            if (!names.contains(pack) && ChimeraDevice.supportsExtension(DeviceManager.physicalDevice, pack)) {
                names.add(pack);
                added.add(pack);
            }
        }
        ProvokingVertex.setLast(ProvokingVertex.offersLast(DeviceManager.physicalDevice));
        chimera$add(ProvokingVertex.last(), ProvokingVertex.EXTENSION, names, added);
        if (!ProvokingVertex.last()) {
            LOGGER.warn("[chimera] no {} last-vertex mode; a pack's flat varyings take each triangle's first vertex,"
                    + " not OpenGL's last", ProvokingVertex.EXTENSION);
        }
        chimera$add(ComputeDerivatives.wanted(DeviceManager.physicalDevice), ComputeDerivatives.EXTENSION, names,
                added);
        for (String ngx : Dlss.deviceExtensions(DeviceManager.physicalDevice)) {
            if (!names.contains(ngx) && ChimeraDevice.supportsExtension(DeviceManager.physicalDevice, ngx)) {
                names.add(ngx);
                added.add(ngx);
            }
        }
        PackDevice packDevice = ChimeraDevice.describe(DeviceManager.physicalDevice, chimera$features, names);
        PackDevice.set(packDevice);
        LOGGER.debug("[chimera] device extensions added: {}", added);
        LOGGER.debug("[chimera] pack device {} (vendor 0x{}, driver {}): features {}, subgroup stages 0x{}"
                        + " operations 0x{}", packDevice.name(), Integer.toHexString(packDevice.vendorId()),
                packDevice.driverId(), packDevice.features(), Integer.toHexString(packDevice.subgroupStages()),
                Integer.toHexString(packDevice.subgroupOperations()));
        if (!packDevice.targetStandIns().isEmpty()) {
            LOGGER.info("[chimera] the driver can't draw to {} as packs do; their images in those are stored as floats",
                    packDevice.targetStandIns().keySet().stream().map(PackConfig::formatName).sorted().toList());
        }
        if (added.isEmpty()) return extensions;
        MemoryStack stack = MemoryStack.stackGet();
        PointerBuffer withPackExtensions = stack.mallocPointer(extensions.remaining() + added.size());
        for (int index = extensions.position(); index < extensions.limit(); index++) {
            withPackExtensions.put(extensions.get(index));
        }
        added.forEach(name -> withPackExtensions.put(stack.UTF8(name)));
        return withPackExtensions.flip();
    }

    @Unique
    private static void chimera$add(boolean wanted, String extension, Set<String> names, List<String> added) {
        if (wanted && names.add(extension)) added.add(extension);
    }
}
