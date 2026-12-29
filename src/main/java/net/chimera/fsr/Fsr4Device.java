// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.render.ChimeraDevice;
import net.chimera.render.ComputeDerivatives;
import net.chimera.render.DeviceFeatureChain;
import net.chimera.render.GraphicsCard;
import net.chimera.render.OptionalPart;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutInt;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;

/**
 * What the shaders of AMD's FSR 4 declare, turned on for every Radeon whose driver offers it, so that FSR 4 can be
 * picked without a restart; any other device is left as it was. AMD's library asks what the GPU offers, not what the
 * device was made with, so FSR 4 may run only where {@link #state} is {@code READY} and {@link #missing} is empty.
 */
public final class Fsr4Device {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** The flags of a Vulkan features struct start after its type and next pointer. */
    private static final int FIRST_FLAG = 16;

    /** One flag of an extension's features struct; two are newer than LWJGL's names. */
    private enum Extra {
        /** The integer models of the RX 6000 and 7000 and the Ryzen chips. */
        SHADER_INTEGER_DOT_PRODUCT("VK_KHR_shader_integer_dot_product", "shaderIntegerDotProduct", 1_000_280_000, 1, 0),
        /** The rest are for the RX 9000's 8-bit float model. */
        COOPERATIVE_MATRIX("VK_KHR_cooperative_matrix", "cooperativeMatrix", 1_000_506_000, 2, 0),
        FLOAT8_MATRIX("VK_EXT_shader_float8", "shaderFloat8CooperativeMatrix", 1_000_567_000, 2, 1),
        MATRIX_CONVERSIONS("VK_NV_cooperative_matrix2", "cooperativeMatrixConversions", 1_000_593_000, 7, 3),
        /** For Frame Generation alone, and turned on only for it. */
        IMAGE_ATOMICS("VK_EXT_shader_image_atomic_int64", "shaderImageInt64Atomics", 1_000_234_000, 2, 0);

        final String extension;
        final String feature;
        private final int structType;
        private final int flags;
        private final int flag;

        Extra(String extension, String feature, int structType, int flags, int flag) {
            this.extension = extension;
            this.feature = feature;
            this.structType = structType;
            this.flags = flags;
            this.flag = flag;
        }

        private long struct(MemoryStack stack) {
            long struct = stack.ncalloc(8, 1, FIRST_FLAG + (flags + 1) / 2 * 8);
            memPutInt(struct, structType);
            return struct;
        }

        boolean offered(VkPhysicalDevice device) {
            if (!ChimeraDevice.supportsExtension(device, extension)) return false;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long struct = struct(stack);
                vkGetPhysicalDeviceFeatures2(device,
                        VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(struct));
                return memGetInt(struct + FIRST_FLAG + 4L * flag) != 0;
            }
        }

        void enable(VkDeviceCreateInfo info, MemoryStack stack) {
            long struct = struct(stack);
            memPutInt(struct + FIRST_FLAG + 4L * flag, 1);
            memPutAddress(struct + 8, info.pNext());
            info.pNext(struct);
        }

        boolean on(VkDeviceCreateInfo info) {
            long struct = DeviceFeatureChain.find(info.pNext(), structType);
            return struct != NULL && memGetInt(struct + FIRST_FLAG + 4L * flag) != 0;
        }
    }

    /** What became of FSR 4's features on the game's device. */
    enum State {
        /** No Radeon under Windows, the only GPUs with an FSR 4. */
        OTHER_CARD,
        /** The device is as for anyone else, and the next start asks for one with the features. */
        NOT_ASKED,
        /** The driver offered the features and then made no device with them, or closed the game over it before. */
        REFUSED,
        /** The player's file has it that way, for a driver that takes the features and fails later. */
        TURNED_OFF,
        READY
    }

    /** Whether a start asks a card that offers the features for them. */
    enum Ask { ALWAYS, IF_WANTED, NEVER }

    /** The features as asked of this card; null for any but a Radeon. */
    private static OptionalPart part;
    private static boolean turnedOff;
    private static boolean hardware;
    /** Whether {@link #state} is Frame Generation's too, which needs one feature more. */
    private static boolean forFrames;
    /** What FSR 4 asks of the game's device by Vulkan's names, and whether each is on; empty but where ready. */
    private static Map<String, Boolean> features = Map.of();

    private Fsr4Device() {}

    /** Whether {@code device} is a Radeon that AMD's library can run on, the only GPUs with an FSR 4. */
    private static boolean radeon(VkPhysicalDevice device) {
        return Platform.get() == Platform.WINDOWS && GraphicsCard.of(device).amd();
    }

    private static Set<Extra> extras(VkPhysicalDevice device, boolean frames) {
        EnumSet<Extra> extras = EnumSet.noneOf(Extra.class);
        for (Extra extra : Extra.values()) {
            if ((frames || extra != Extra.IMAGE_ATOMICS) && extra.offered(device)) extras.add(extra);
        }
        // the float model needs both, and the conversions are of its matrices
        if (!extras.contains(Extra.COOPERATIVE_MATRIX) || !extras.contains(Extra.FLOAT8_MATRIX)) {
            extras.retainAll(EnumSet.of(Extra.SHADER_INTEGER_DOT_PRODUCT));
        }
        return extras;
    }

    /** Looks for the hardware {@code device} may have for FSR 4's float model, before the game's device is made. */
    static boolean findHardware(VkPhysicalDevice device) {
        hardware = radeon(device) && extras(device, false).contains(Extra.FLOAT8_MATRIX);
        return hardware;
    }

    /** Whether the driver offers FSR 4's float model, as for the RX 9000 series, whose hardware runs it fast. */
    static boolean hardware() {
        return hardware;
    }

    /**
     * Adds the features and their extensions to {@code info}, which already chains Chimera's own, where {@code device}
     * is a Radeon that offers any and {@code asked} may be asked for them, for Frame Generation's {@code frames} too;
     * false where {@code info} stays as it is. {@code stack} must outlast vkCreateDevice.
     */
    static boolean enable(VkPhysicalDevice device, VkDeviceCreateInfo info, OptionalPart asked, boolean frames,
            Ask ask, MemoryStack stack) {
        part = radeon(device) ? asked : null;
        turnedOff = ask == Ask.NEVER;
        features = Map.of();
        forFrames = frames;
        if (part == null || turnedOff) return false;
        Set<Extra> extras = extras(device, frames);
        if (extras.isEmpty()) {
            // too old a card or driver, which isn't asked for what it doesn't have
            features = Map.of(Extra.SHADER_INTEGER_DOT_PRODUCT.feature, false);
            return false;
        }
        if (!part.ask(ask == Ask.IF_WANTED)) return false;
        nameExtensions(info, extras, stack);
        extras.forEach(extra -> extra.enable(info, stack));
        boolean float8 = extras.contains(Extra.FLOAT8_MATRIX);
        long at11 = DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES);
        long at12 = DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES);
        VkPhysicalDeviceVulkan11Features on11 = at11 == NULL ? VkPhysicalDeviceVulkan11Features.calloc(stack)
                : VkPhysicalDeviceVulkan11Features.create(at11);
        VkPhysicalDeviceVulkan12Features on12 = at12 == NULL ? VkPhysicalDeviceVulkan12Features.calloc(stack)
                : VkPhysicalDeviceVulkan12Features.create(at12);
        if (float8) enableCore(device, on11, on12);
        features = read(info, on11, on12, float8, frames);
        return true;
    }

    /** The driver made no device with the features: it returned the VkResult {@code result}. */
    static void refused(int result) {
        part.refused();
        features = Map.of();
        LOGGER.warn("[chimera] the graphics driver refused a device with FSR 4's features, Vulkan result {}; making it"
                + " without them", result);
    }

    private static void nameExtensions(VkDeviceCreateInfo info, Set<Extra> extras, MemoryStack stack) {
        PointerBuffer named = info.ppEnabledExtensionNames();
        PointerBuffer all = stack.mallocPointer((named == null ? 0 : named.remaining()) + extras.size());
        if (named != null) all.put(named);
        extras.forEach(extra -> all.put(stack.UTF8(extra.extension)));
        info.ppEnabledExtensionNames(all.flip());
    }

    private static void enableCore(VkPhysicalDevice device, VkPhysicalDeviceVulkan11Features on11,
            VkPhysicalDeviceVulkan12Features on12) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceVulkan12Features offered12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                    .sType$Default();
            VkPhysicalDeviceVulkan11Features offered11 = VkPhysicalDeviceVulkan11Features.calloc(stack)
                    .sType$Default().pNext(offered12.address());
            vkGetPhysicalDeviceFeatures2(device,
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(offered11.address()));
            if (offered11.variablePointersStorageBuffer()) on11.variablePointersStorageBuffer(true);
            if (offered11.variablePointers()) on11.variablePointers(true);
            if (offered12.vulkanMemoryModel()) on12.vulkanMemoryModel(true);
        }
    }

    private static Map<String, Boolean> read(VkDeviceCreateInfo info, VkPhysicalDeviceVulkan11Features on11,
            VkPhysicalDeviceVulkan12Features on12, boolean float8, boolean frames) {
        Map<String, Boolean> read = new LinkedHashMap<>();
        read.put("shaderFloat16", on12.shaderFloat16());
        read.put("shaderInt8", on12.shaderInt8());
        read.put("computeDerivativeGroupLinear", ComputeDerivatives.on(info));
        for (Extra extra : Extra.values()) {
            if (extra == Extra.IMAGE_ATOMICS && !frames) continue;
            if (float8 || extra == Extra.SHADER_INTEGER_DOT_PRODUCT) read.put(extra.feature, extra.on(info));
        }
        if (float8) {
            read.put("vulkanMemoryModel", on12.vulkanMemoryModel());
            read.put("variablePointers", on11.variablePointers());
            read.put("storageBuffer16BitAccess", on11.storageBuffer16BitAccess());
        }
        return read;
    }

    static State state() {
        if (part == null) return State.OTHER_CARD;
        if (turnedOff) return State.TURNED_OFF;
        if (part.refuses()) return State.REFUSED;
        // a card that offers nothing has nothing to wait for
        return part.on() || !features.isEmpty() ? State.READY : State.NOT_ASKED;
    }

    static State stateForFrames() {
        return state() == State.READY && !forFrames ? State.NOT_ASKED : state();
    }

    /** {@link #state}, with each feature by Vulkan's name, for the log. */
    static String describe() {
        return switch (state()) {
            case OTHER_CARD -> "not a Radeon, so nothing for FSR 4";
            case NOT_ASKED -> "a Radeon, made without what FSR 4 needs until the next start";
            case REFUSED -> "the driver refused what FSR 4 needs";
            case TURNED_OFF -> "a Radeon, with FSR 4 turned off in the settings file";
            case READY -> features.entrySet().stream().map(feature -> feature.getKey()
                    + (feature.getValue() ? " on" : " MISSING")).collect(Collectors.joining(", "));
        };
    }

    /** What FSR 4's upscaler lacks on the game's device. */
    static List<String> missing() {
        return missingForFrames().stream().filter(feature -> !feature.equals(Extra.IMAGE_ATOMICS.feature)).toList();
    }

    /** What FSR 4's frame generation lacks. AMD's own sample runs without the matrix conversions. */
    static List<String> missingForFrames() {
        return features.entrySet().stream()
                .filter(feature -> !feature.getValue() && !feature.getKey().equals(Extra.MATRIX_CONVERSIONS.feature))
                .map(Map.Entry::getKey).toList();
    }
}
