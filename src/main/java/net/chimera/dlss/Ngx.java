// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memAllocPointer;
import static org.lwjgl.system.MemoryUtil.memCalloc;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutByte;
import static org.lwjgl.system.MemoryUtil.memPutInt;
import static org.lwjgl.system.MemoryUtil.memUTF8;

/** NGX initialised on one Vulkan device, and the DLSS support it reports. */
public final class Ngx implements AutoCloseable {
    /** Chimera's NGX project, GUID-like as NGX asks of a custom engine. */
    public static final String PROJECT_ID = "6d1d8a3e-5b0c-4f7e-9a42-c4e1d7b0f35a";
    static final int FEATURE_SUPER_SAMPLING = 1;
    private static final int LOGGING_ON = 1;

    /** Chimera's version, the folder NGX writes to, and the folders it loads nvngx_dlss.dll from. */
    public record Setup(String engineVersion, Path dataFolder, List<Path> featureFolders) {}

    /** Whether DLSS may run on NGX's device, and if not, why. */
    public record Support(boolean available, boolean needsUpdatedDriver, int minDriverMajor, int minDriverMinor,
            int initResult) {}

    /** NGX's render size for a display size and quality, and the dynamic resolution range. */
    public record RenderSize(int width, int height, int minWidth, int minHeight, int maxWidth, int maxHeight) {}

    /** NVSDK_NGX_PerfQuality_Value. */
    public enum Quality {
        PERFORMANCE(0), BALANCED(1), QUALITY(2), ULTRA_PERFORMANCE(3), DLAA(5);

        final int value;

        Quality(int value) {
            this.value = value;
        }
    }

    /** NVSDK_NGX_DLSS_Hint_Render_Preset: DLSS's model; AUTO leaves NVIDIA's pick for each mode. */
    public enum Preset {
        AUTO(0), K(11), M(13), L(12);

        final int value;

        Preset(int value) {
            this.value = value;
        }
    }

    final NgxCore core;
    final NgxParameters.Layout layout;
    final VkDevice device;
    private final Application application;
    private final NgxParameters capabilities;
    /** Whether this started NGX on the device, and so shuts it down. */
    private final boolean owned;
    private boolean closed;

    private Ngx(NgxCore core, NgxParameters.Layout layout, VkDevice device, Application application,
            NgxParameters capabilities, boolean owned) {
        this.core = core;
        this.layout = layout;
        this.device = device;
        this.application = application;
        this.capabilities = capabilities;
        this.owned = owned;
    }

    /** The instance extensions NGX needs for DLSS, asked before an instance exists. */
    public static List<String> instanceExtensions(NgxCore core, Setup setup) {
        try (Application application = new Application(setup); MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.callocInt(1);
            PointerBuffer properties = stack.callocPointer(1);
            int result = core.instanceExtensions(application.discovery, memAddress(count), memAddress(properties));
            if (result == NgxCore.RESULT_NOT_IMPLEMENTED) return required(core, true);
            check("instance extension requirements", result);
            return properties(properties.get(0), count.get(0));
        }
    }

    /** NVSDK_NGX_FeatureRequirement, with the call's result. */
    record Requirement(int result, int unsupported, int minArchitecture) {}

    /** NVSDK_NGX_Feature_Support_Result bits for {@code physical}; 0 when supported or unknown. */
    public static int unsupported(NgxCore core, VkPhysicalDevice physical, Setup setup) {
        try {
            Requirement requirement = requirement(core, physical, setup);
            return NgxCore.succeeded(requirement.result()) ? requirement.unsupported() : 0;
        } catch (RuntimeException unknown) {
            return 0;
        }
    }

    static Requirement requirement(NgxCore core, VkPhysicalDevice physical, Setup setup) {
        try (Application application = new Application(setup); MemoryStack stack = MemoryStack.stackPush()) {
            // NVSDK_NGX_FeatureRequirement: support bits, minimum architecture, minimum OS version
            ByteBuffer requirement = stack.calloc(264);
            int result = core.featureRequirements(physical.getInstance().address(), physical.address(),
                    application.discovery, memAddress(requirement));
            return new Requirement(result, requirement.getInt(0), requirement.getInt(4));
        }
    }

    public static List<String> deviceExtensions(NgxCore core, VkPhysicalDevice physical, Setup setup) {
        try (Application application = new Application(setup); MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.callocInt(1);
            PointerBuffer properties = stack.callocPointer(1);
            int result = core.deviceExtensions(physical.getInstance().address(), physical.address(),
                    application.discovery, memAddress(count), memAddress(properties));
            if (result == NgxCore.RESULT_NOT_IMPLEMENTED) return required(core, false);
            check("device extension requirements", result);
            return properties(properties.get(0), count.get(0));
        }
    }

    /** The legacy query, for cores without the per-feature one. */
    private static List<String> required(NgxCore core, boolean instance) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer instanceCount = stack.callocInt(1);
            PointerBuffer instanceNames = stack.callocPointer(1);
            IntBuffer deviceCount = stack.callocInt(1);
            PointerBuffer deviceNames = stack.callocPointer(1);
            check("required extensions", core.requiredExtensions(memAddress(instanceCount),
                    memAddress(instanceNames), memAddress(deviceCount), memAddress(deviceNames)));
            long names = instance ? instanceNames.get(0) : deviceNames.get(0);
            int count = instance ? instanceCount.get(0) : deviceCount.get(0);
            List<String> extensions = new ArrayList<>();
            for (int index = 0; names != NULL && index < count; index++) {
                extensions.add(memUTF8(memGetAddress(names + (long) index * Long.BYTES)));
            }
            return extensions;
        }
    }

    private static List<String> properties(long properties, int count) {
        List<String> names = new ArrayList<>();
        if (properties == NULL) return names;
        for (VkExtensionProperties extension : VkExtensionProperties.create(properties, count)) {
            names.add(extension.extensionNameString());
        }
        return names;
    }

    /** Initialises NGX on {@code device}, created with the extensions NGX asked for. */
    public static Ngx init(NgxCore core, VkDevice device, Setup setup) {
        return init(core, device, setup, false);
    }

    /**
     * As {@link #init(NgxCore, VkDevice, Setup)}. With {@code shared}, Streamline runs on the device and has
     * started NGX there for its own features: NGX keeps one state for a device, so a shutdown here would end
     * Streamline's features too. This then takes the NGX Streamline started and leaves its shutdown to
     * Streamline; only where Streamline started none does it start its own.
     */
    public static Ngx init(NgxCore core, VkDevice device, Setup setup, boolean shared) {
        Application application = new Application(setup);
        boolean initialised = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!shared || !started(core)) {
                VkPhysicalDevice physical = device.getPhysicalDevice();
                long getInstanceProcAddr = VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
                check("init", core.init(application.projectId, application.engineVersion, application.dataPath,
                        physical.getInstance().address(), physical.address(), device.address(),
                        getInstanceProcAddr, device.getCapabilities().vkGetDeviceProcAddr,
                        application.featureInfo));
                initialised = true;
            }
            // NGX allocates parameter maps only once initialised
            NgxParameters.Layout layout = NgxParameters.candidates().stream()
                    .filter(candidate -> NgxParameters.roundTrips(core, candidate)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("no known vtable layout for NGX parameter maps"));
            PointerBuffer out = stack.callocPointer(1);
            check("capability parameters", core.capabilityParameters(memAddress(out)));
            return new Ngx(core, layout, device, application, new NgxParameters(out.get(0), layout), initialised);
        } catch (RuntimeException failure) {
            if (initialised) core.shutdown(device.address());
            application.close();
            throw failure;
        }
    }

    /** Whether NGX already runs in this process, as its parameter maps exist only then. */
    private static boolean started(NgxCore core) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer out = stack.callocPointer(1);
            if (!NgxCore.succeeded(core.allocateParameters(memAddress(out))) || out.get(0) == NULL) return false;
            core.destroyParameters(out.get(0));
            return true;
        }
    }

    /** Whether closing this shuts NGX down on the device. */
    public boolean owned() {
        return owned;
    }

    public Support support() {
        return new Support(capabilities.getInt("SuperSampling.Available", 0) != 0,
                capabilities.getInt("SuperSampling.NeedsUpdatedDriver", 0) != 0,
                capabilities.getUnsigned("SuperSampling.MinDriverVersionMajor", 0),
                capabilities.getUnsigned("SuperSampling.MinDriverVersionMinor", 0),
                capabilities.getInt("SuperSampling.FeatureInitResult", 0));
    }

    public RenderSize renderSize(int width, int height, Quality quality) {
        long callback = capabilities.getPointer("DLSSOptimalSettingsCallback");
        if (callback == NULL) throw new IllegalStateException("DLSS reports no optimal settings");
        capabilities.setUnsigned("Width", width);
        capabilities.setUnsigned("Height", height);
        capabilities.setInt("PerfQualityValue", quality.value);
        // older DLSS libraries still read it
        capabilities.setInt("RTXValue", 0);
        check("optimal settings", NgxCore.POINTER_TO_INT.call(callback, capabilities.address()));
        int optimalWidth = capabilities.getUnsigned("OutWidth", 0);
        int optimalHeight = capabilities.getUnsigned("OutHeight", 0);
        return new RenderSize(optimalWidth, optimalHeight,
                capabilities.getUnsigned("DLSS.Get.Dynamic.Min.Render.Width", optimalWidth),
                capabilities.getUnsigned("DLSS.Get.Dynamic.Min.Render.Height", optimalHeight),
                capabilities.getUnsigned("DLSS.Get.Dynamic.Max.Render.Width", optimalWidth),
                capabilities.getUnsigned("DLSS.Get.Dynamic.Max.Render.Height", optimalHeight));
    }

    /** Shuts NGX down on this device, once, where this started it; release every feature first. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        core.destroyParameters(capabilities.address());
        if (owned) core.shutdown(device.address());
        application.close();
    }

    /** Whether RenderDoc's Vulkan layer is on; it wraps the handles NGX gets, so NGX's queries fail. */
    public static boolean renderDocLayer() {
        return "1".equals(System.getenv("ENABLE_VULKAN_RENDERDOC_CAPTURE"));
    }

    /** A NUL-terminated wchar_t string, little-endian: two bytes a unit on Windows, four on Linux. */
    static byte[] wideString(String text, boolean fourBytes) {
        byte[] units = text.getBytes(Charset.forName(fourBytes ? "UTF-32LE" : "UTF-16LE"));
        return Arrays.copyOf(units, units.length + (fourBytes ? 4 : 2));
    }

    static void check(String step, int result) {
        if (!NgxCore.succeeded(result)) {
            throw new IllegalStateException("NGX " + step + " failed: " + NgxCore.result(result));
        }
    }

    /** A Setup in native memory, for as long as NGX may read it. */
    private static final class Application implements AutoCloseable {
        private final List<ByteBuffer> owned = new ArrayList<>();
        private final PointerBuffer paths;
        final long projectId;
        final long engineVersion;
        final long dataPath;
        final long featureInfo;
        final long discovery;

        Application(Setup setup) {
            projectId = own(memUTF8(PROJECT_ID));
            engineVersion = own(memUTF8(setup.engineVersion()));
            dataPath = own(wide(setup.dataFolder().toAbsolutePath().toString()));
            paths = memAllocPointer(Math.max(1, setup.featureFolders().size()));
            for (Path folder : setup.featureFolders()) {
                paths.put(own(wide(folder.toAbsolutePath().toString())));
            }
            paths.flip();
            // NVSDK_NGX_FeatureCommonInfo: path list, internal data, then log callback, level, other sinks off
            featureInfo = own(memCalloc(40));
            memPutAddress(featureInfo, setup.featureFolders().isEmpty() ? NULL : memAddress(paths));
            memPutInt(featureInfo + 8, setup.featureFolders().size());
            memPutAddress(featureInfo + 24, NgxLog.INSTANCE.address());
            memPutInt(featureInfo + 32, LOGGING_ON);
            memPutByte(featureInfo + 36, (byte) 1);
            // NVSDK_NGX_FeatureDiscoveryInfo: SDK version, feature, project identifier, data path, feature info
            discovery = own(memCalloc(56));
            memPutInt(discovery, NgxCore.SDK_VERSION);
            memPutInt(discovery + 4, FEATURE_SUPER_SAMPLING);
            memPutInt(discovery + 8, 1);
            memPutAddress(discovery + 16, projectId);
            memPutAddress(discovery + 32, engineVersion);
            memPutAddress(discovery + 40, dataPath);
            memPutAddress(discovery + 48, featureInfo);
        }

        private static ByteBuffer wide(String text) {
            byte[] bytes = wideString(text, Platform.get() == Platform.LINUX);
            return memCalloc(bytes.length).put(0, bytes);
        }

        private long own(ByteBuffer buffer) {
            owned.add(buffer);
            return memAddress(buffer);
        }

        @Override
        public void close() {
            for (ByteBuffer buffer : owned) memFree(buffer);
            owned.clear();
            memFree(paths);
        }
    }
}
