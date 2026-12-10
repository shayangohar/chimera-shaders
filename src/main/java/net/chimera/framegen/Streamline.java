// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.dlss.NativeCall;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memCalloc;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetByte;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutByte;
import static org.lwjgl.system.MemoryUtil.memPutFloat;
import static org.lwjgl.system.MemoryUtil.memPutInt;
import static org.lwjgl.system.MemoryUtil.memPutLong;
import static org.lwjgl.system.MemoryUtil.memUTF16;
import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint64;
import static org.lwjgl.vulkan.VK10.VK_LUID_SIZE;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;

/**
 * NVIDIA's Streamline, loaded from a folder of its libraries and used with its manual hooking: the host calls
 * Streamline's versions of the few Vulkan functions it intercepts, and the plain ones everywhere else.
 */
public final class Streamline implements AutoCloseable, GenerationFrames.Calls {
    /** sl::Feature. */
    public static final int REFLEX = 3;
    public static final int PCL = 4;
    public static final int FRAME_GENERATION = 1000;
    /** sl::Result::eOk. */
    public static final int OK = 0;
    /** sl::FeatureRequirementFlags. */
    public static final int REQUIRES_VSYNC_OFF = 1 << 3;
    public static final int REQUIRES_HARDWARE_SCHEDULING = 1 << 4;
    /** sl::BufferType. */
    public static final int BUFFER_DEPTH = 0;
    public static final int BUFFER_MOTION_VECTORS = 1;
    public static final int BUFFER_HUDLESS_COLOUR = 2;
    public static final int BUFFER_UI_ALPHA = 69;
    /** sl::ResourceLifecycle::eValidUntilPresent. */
    public static final int VALID_UNTIL_PRESENT = 1;
    /** sl::PCLMarker. */
    public static final int MARKER_SIMULATION_START = 0;
    public static final int MARKER_SIMULATION_END = 1;
    public static final int MARKER_RENDER_SUBMIT_START = 2;
    public static final int MARKER_RENDER_SUBMIT_END = 3;
    public static final int MARKER_PRESENT_START = 4;
    public static final int MARKER_PRESENT_END = 5;
    /** sl::DLSSGMode. */
    public static final int GENERATION_OFF = 0;
    public static final int GENERATION_ON = 1;
    /** sl::DLSSGFlags::eRetainResourcesWhenOff. */
    public static final int RETAIN_RESOURCES_WHEN_OFF = 1 << 3;
    /** sl::ReflexMode. */
    public static final int REFLEX_OFF = 0;
    public static final int REFLEX_LOW_LATENCY = 1;
    public static final int REFLEX_BOOST = 2;

    /** sl::PreferenceFlags: no command list tracking, manual hooking, tags by frame; no downloads by Streamline. */
    private static final long PREFERENCES = 1 | 1 << 2 | 1 << 7;
    private static final int RENDER_API_VULKAN = 2;
    private static final int LOG_DEFAULT = 1;
    private static final int LOG_VERBOSE = 2;
    /** sl::Boolean. */
    private static final byte TRUE = 1;
    private static final byte FALSE = 0;
    private static final String[] RESULTS = {"eOk", "eErrorIO", "eErrorDriverOutOfDate", "eErrorOSOutOfDate",
            "eErrorOSDisabledHWS", "eErrorDeviceNotCreated", "eErrorNoSupportedAdapterFound",
            "eErrorAdapterNotSupported", "eErrorNoPlugins", "eErrorVulkanAPI", "eErrorDXGIAPI", "eErrorD3DAPI",
            "eErrorNRDAPI", "eErrorNVAPI", "eErrorReflexAPI", "eErrorNGXFailed", "eErrorJSONParsing",
            "eErrorMissingProxy", "eErrorMissingResourceState", "eErrorInvalidIntegration",
            "eErrorMissingInputParameter", "eErrorNotInitialized", "eErrorComputeFailed", "eErrorInitNotCalled",
            "eErrorExceptionHandler", "eErrorInvalidParameter", "eErrorMissingConstants",
            "eErrorDuplicatedConstants", "eErrorMissingOrInvalidAPI", "eErrorCommonConstantsMissing",
            "eErrorUnsupportedInterface", "eErrorFeatureMissing", "eErrorFeatureNotSupported",
            "eErrorFeatureMissingHooks", "eErrorFeatureFailedToLoad", "eErrorFeatureWrongPriority",
            "eErrorFeatureMissingDependency", "eErrorFeatureManagerInvalidState", "eErrorInvalidState",
            "eWarnOutOfVRAM"};

    private static final NativeCall NO_ARGUMENTS = NativeCall.returningInt();
    private static final NativeCall POINTER = NativeCall.returningInt(ffi_type_pointer);
    private static final NativeCall POINTER_WORD = NativeCall.returningInt(ffi_type_pointer, ffi_type_uint64);
    private static final NativeCall TWO_POINTERS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall THREE_POINTERS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer);
    private static final NativeCall NUMBER_POINTER = NativeCall.returningInt(ffi_type_uint32, ffi_type_pointer);
    private static final NativeCall TWO_NUMBERS = NativeCall.returningInt(ffi_type_uint32, ffi_type_uint32);
    private static final NativeCall NUMBER_TWO_POINTERS = NativeCall.returningInt(ffi_type_uint32,
            ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall TAGS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_uint32, ffi_type_pointer);
    private static final NativeCall PROC_ADDRESS = NativeCall.returningPointer(ffi_type_pointer, ffi_type_pointer);

    private static final SlLayout.Struct PREFERENCES_STRUCT = SlLayout.struct("Preferences");
    private static final SlLayout.Struct REQUIREMENTS = SlLayout.struct("FeatureRequirements");
    private static final SlLayout.Struct ADAPTER = SlLayout.struct("AdapterInfo");
    private static final SlLayout.Struct RESOURCE = SlLayout.struct("Resource");
    private static final SlLayout.Struct TAG = SlLayout.struct("ResourceTag");
    private static final SlLayout.Struct VIEWPORT = SlLayout.struct("ViewportHandle");
    private static final SlLayout.Struct CONSTANTS = SlLayout.struct("Constants");
    private static final SlLayout.Struct OPTIONS = SlLayout.struct("DLSSGOptions");
    private static final SlLayout.Struct STATE = SlLayout.struct("DLSSGState");
    private static final SlLayout.Struct REFLEX_OPTIONS = SlLayout.struct("ReflexOptions");
    private static final SlLayout.Struct REFLEX_STATE = SlLayout.struct("ReflexState");
    private static final SlLayout.Struct REFLEX_REPORT = SlLayout.struct("ReflexReport");
    private static final SlLayout.Struct REFLEX_REPORT_2 = SlLayout.struct("ReflexReport2");
    /** sl::Result::eErrorFeatureMissing, as Streamline answers for a plugin that isn't running. */
    public static final int FEATURE_MISSING = 31;
    /** sl::Boolean::eInvalid, the header's value for a reserved option. */
    private static final byte INVALID = 2;

    /** A version as Streamline reports it; all zero when unknown. */
    public record Version(int major, int minor, int build) {
        @Override
        public String toString() {
            return major + "." + minor + "." + build;
        }
    }

    /** What a feature needs of this machine, beside what Streamline found here. */
    public record Requirements(int flags, Version osDetected, Version osRequired, Version driverDetected,
            Version driverRequired) {}

    /** A Vulkan image Streamline reads, in {@code layout} when it does. */
    public record Image(long image, long view, int layout, int format, int width, int height, int usage) {}

    /** {@code image} as one of a frame's inputs, of which Streamline reads the top left width x height. */
    public record Tag(int buffer, Image image, int width, int height) {}

    /**
     * sl::Constants for one frame. Matrices are row-major, sixteen floats, and carry no jitter; the motion scale
     * turns the stored motion into fractions of the screen.
     */
    public record Constants(float[] viewToClip, float[] clipToView, float[] clipToPreviousClip,
            float[] previousClipToClip, float jitterX, float jitterY, float motionScaleX, float motionScaleY,
            float[] position, float[] up, float[] right, float[] forward, float near, float far, float fov,
            float aspect, boolean depthInverted, boolean motionJittered, boolean reset) {}

    /** sl::DLSSGState: a zero status is fine. */
    public record GenerationState(int status, int minSize, int framesPresented, int maxFramesToGenerate,
            long memoryBytes) {}

    /**
     * What the driver timed of the frames Reflex's markers named: how many of its last 64 it has timed, and their
     * mean time from the simulation's start to the GPU's last work, in microseconds.
     */
    public record ReflexLatency(boolean lowLatency, int frames, long meanMicros) {}

    public final Path folder;
    private final SharedLibrary library;
    private final Map<String, Long> functions = new ConcurrentHashMap<>();
    /** The plugins' functions, by name, while the plugins they came from stay loaded. */
    private final Map<String, Long> pluginFunctions = new ConcurrentHashMap<>();
    private final List<ByteBuffer> owned = new ArrayList<>();
    private final long viewport;
    private final long constants;
    private final long options;
    private final long state;
    private final long reflexOptions;
    private final long reflexState;
    private final long tokenOut;
    private final long frameIndex;
    private boolean initialised;

    private Streamline(Path folder, SharedLibrary library) {
        this.folder = folder;
        this.library = library;
        this.viewport = own(VIEWPORT.size());
        VIEWPORT.init(viewport);
        this.constants = own(CONSTANTS.size());
        this.options = own(OPTIONS.size());
        this.state = own(STATE.size());
        this.reflexOptions = own(REFLEX_OPTIONS.size());
        this.reflexState = own(REFLEX_STATE.size());
        this.tokenOut = own(Long.BYTES);
        this.frameIndex = own(Integer.BYTES);
    }

    /** Loads the interposer from {@code folder}; throws IllegalStateException when it won't load. */
    public static Streamline load(Path folder) {
        try {
            return new Streamline(folder, apiCreateLibrary(folder.resolve("sl.interposer.dll").toString()));
        } catch (UnsatisfiedLinkError failure) {
            throw new IllegalStateException("Streamline won't load: " + failure.getMessage(), failure);
        }
    }

    /**
     * slInit, before any Vulkan instance exists, for Frame Generation with Reflex and PCL on Vulkan. Streamline
     * finds its plugins in {@link #folder} and logs to debug.log, and to sl.log in {@code logs} when given.
     */
    public void init(String engineVersion, String projectId, boolean verbose, Path logs) {
        long preferences = own(PREFERENCES_STRUCT.size());
        PREFERENCES_STRUCT.init(preferences);
        long paths = own(Long.BYTES);
        memPutAddress(paths, own(memUTF16(folder.toAbsolutePath().toString())));
        long features = own(3 * Integer.BYTES);
        memPutInt(features, FRAME_GENERATION);
        memPutInt(features + 4, REFLEX);
        memPutInt(features + 8, PCL);
        memPutInt(preferences + SlLayout.offset("Preferences.logLevel"), verbose ? LOG_VERBOSE : LOG_DEFAULT);
        memPutAddress(preferences + SlLayout.offset("Preferences.pathsToPlugins"), paths);
        memPutInt(preferences + SlLayout.offset("Preferences.numPathsToPlugins"), 1);
        if (logs != null) {
            memPutAddress(preferences + SlLayout.offset("Preferences.pathToLogsAndData"),
                    own(memUTF16(logs.toAbsolutePath().toString())));
        }
        memPutAddress(preferences + SlLayout.offset("Preferences.logMessageCallback"),
                StreamlineLog.INSTANCE.address());
        memPutLong(preferences + SlLayout.offset("Preferences.flags"), PREFERENCES);
        memPutAddress(preferences + SlLayout.offset("Preferences.featuresToLoad"), features);
        memPutInt(preferences + SlLayout.offset("Preferences.numFeaturesToLoad"), 3);
        memPutAddress(preferences + SlLayout.offset("Preferences.engineVersion"), own(memUTF8(engineVersion)));
        memPutAddress(preferences + SlLayout.offset("Preferences.projectId"), own(memUTF8(projectId)));
        memPutInt(preferences + SlLayout.offset("Preferences.renderAPI"), RENDER_API_VULKAN);
        check("slInit", POINTER_WORD.call(function("slInit"), preferences, SlLayout.sdkVersion()));
        initialised = true;
    }

    /**
     * The sl::Result of asking whether {@code feature} runs on {@code physical}. Streamline asks the plugin about
     * the GPU only when it is given the GPU's LUID; without one it answers for the machine.
     */
    public int supported(int feature, VkPhysicalDevice physical) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceIDProperties identity = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
            vkGetPhysicalDeviceProperties2(physical, VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                    .pNext(identity.address()));
            long adapter = memAddress(stack.calloc(8, ADAPTER.size()));
            ADAPTER.init(adapter);
            if (identity.deviceLUIDValid()) {
                memPutAddress(adapter + SlLayout.offset("AdapterInfo.deviceLUID"), memAddress(identity.deviceLUID()));
                memPutInt(adapter + SlLayout.offset("AdapterInfo.deviceLUIDSizeInBytes"), VK_LUID_SIZE);
            }
            memPutAddress(adapter + SlLayout.offset("AdapterInfo.vkPhysicalDevice"), physical.address());
            return NUMBER_POINTER.call(function("slIsFeatureSupported"), feature, adapter);
        }
    }

    public Requirements requirements(int feature) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long address = memAddress(stack.calloc(8, REQUIREMENTS.size()));
            REQUIREMENTS.init(address);
            check("slGetFeatureRequirements", NUMBER_POINTER.call(function("slGetFeatureRequirements"), feature,
                    address));
            return new Requirements(memGetInt(address + SlLayout.offset("FeatureRequirements.flags")),
                    version(address + SlLayout.offset("FeatureRequirements.osVersionDetected")),
                    version(address + SlLayout.offset("FeatureRequirements.osVersionRequired")),
                    version(address + SlLayout.offset("FeatureRequirements.driverVersionDetected")),
                    version(address + SlLayout.offset("FeatureRequirements.driverVersionRequired")));
        }
    }

    private static Version version(long address) {
        return new Version(memGetInt(address), memGetInt(address + 4), memGetInt(address + 8));
    }

    /**
     * Loads or unloads {@code feature}'s plugin. A plugin that makes swapchains may change only while none exists:
     * a swapchain it made is its own object, which crashes any other code that takes it.
     */
    public int setLoaded(int feature, boolean loaded) {
        // a reloaded plugin may hand out new addresses
        pluginFunctions.clear();
        return TWO_NUMBERS.call(function("slSetFeatureLoaded"), feature, loaded ? 1 : 0);
    }

    /** Streamline's version of the Vulkan function {@code name}, which takes no instance to find. */
    public long proxy(String name) {
        // found first: a map can't be filled from inside its own fill
        long find = function("vkGetInstanceProcAddr");
        return functions.computeIfAbsent(name, key -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long proxy = PROC_ADDRESS.callWord(find, NULL, memAddress(stack.UTF8(key)));
                if (proxy == NULL) throw new IllegalStateException("Streamline has no " + key);
                return proxy;
            }
        });
    }

    public int createInstance(long createInfo, long instanceOut) {
        return JNI.callPPPI(createInfo, NULL, instanceOut, proxy("vkCreateInstance"));
    }

    /** Streamline learns each device's instance here, which its device creation needs. */
    public int enumeratePhysicalDevices(long instance, long countOut, long devicesOut) {
        return JNI.callPPPI(instance, countOut, devicesOut, proxy("vkEnumeratePhysicalDevices"));
    }

    /** Creates the device with what the loaded plugins ask for added, and starts the plugins on it. */
    public int createDevice(long physicalDevice, long createInfo, long deviceOut) {
        return JNI.callPPPPI(physicalDevice, createInfo, NULL, deviceOut, proxy("vkCreateDevice"));
    }

    public int createWin32Surface(long instance, long createInfo, long surfaceOut) {
        return JNI.callPPPPI(instance, createInfo, NULL, surfaceOut, proxy("vkCreateWin32SurfaceKHR"));
    }

    public void destroySurface(long instance, long surface) {
        JNI.callPJPV(instance, surface, NULL, proxy("vkDestroySurfaceKHR"));
    }

    public int createSwapchain(long device, long createInfo, long swapchainOut) {
        return JNI.callPPPPI(device, createInfo, NULL, swapchainOut, proxy("vkCreateSwapchainKHR"));
    }

    public void destroySwapchain(long device, long swapchain) {
        JNI.callPJPV(device, swapchain, NULL, proxy("vkDestroySwapchainKHR"));
    }

    public int swapchainImages(long device, long swapchain, long countOut, long imagesOut) {
        return JNI.callPJPPI(device, swapchain, countOut, imagesOut, proxy("vkGetSwapchainImagesKHR"));
    }

    public int acquireNextImage(long device, long swapchain, long timeout, long semaphore, long fence,
            long indexOut) {
        return JNI.callPJJJJPI(device, swapchain, timeout, semaphore, fence, indexOut,
                proxy("vkAcquireNextImageKHR"));
    }

    public int present(long queue, long presentInfo) {
        return JNI.callPPI(queue, presentInfo, proxy("vkQueuePresentKHR"));
    }

    public int deviceWaitIdle(long device) {
        return JNI.callPI(device, proxy("vkDeviceWaitIdle"));
    }

    /** The token for frame {@code index}, which every per-frame call takes; NULL when Streamline gives none. */
    @Override
    public long frameToken(int index) {
        memPutInt(frameIndex, index);
        memPutAddress(tokenOut, NULL);
        int result = TWO_POINTERS.call(function("slGetNewFrameToken"), tokenOut, frameIndex);
        return result == OK ? memGetAddress(tokenOut) : NULL;
    }

    /** Waits for the moment Reflex wants the frame's simulation to start. */
    @Override
    public int reflexSleep(long token) {
        long sleep = feature(REFLEX, "slReflexSleep");
        return sleep == NULL ? FEATURE_MISSING : POINTER.call(sleep, token);
    }

    public int reflexMode(int mode) {
        REFLEX_OPTIONS.init(reflexOptions);
        memPutInt(reflexOptions + SlLayout.offset("ReflexOptions.mode"), mode);
        long set = feature(REFLEX, "slReflexSetOptions");
        return set == NULL ? FEATURE_MISSING : POINTER.call(set, reflexOptions);
    }

    @Override
    public int marker(int marker, long token) {
        long set = feature(PCL, "slPCLSetMarker");
        return set == NULL ? FEATURE_MISSING : NUMBER_POINTER.call(set, marker, token);
    }

    /** The frame's camera, once a frame. */
    @Override
    public int setConstants(long token, Constants frame) {
        CONSTANTS.init(constants);
        matrix("Constants.cameraViewToClip", frame.viewToClip());
        matrix("Constants.clipToCameraView", frame.clipToView());
        matrix("Constants.clipToLensClip", IDENTITY);
        matrix("Constants.clipToPrevClip", frame.clipToPreviousClip());
        matrix("Constants.prevClipToClip", frame.previousClipToClip());
        floats("Constants.jitterOffset", frame.jitterX(), frame.jitterY());
        floats("Constants.mvecScale", frame.motionScaleX(), frame.motionScaleY());
        floats("Constants.cameraPinholeOffset", 0, 0);
        floats("Constants.cameraPos", frame.position());
        floats("Constants.cameraUp", frame.up());
        floats("Constants.cameraRight", frame.right());
        floats("Constants.cameraFwd", frame.forward());
        floats("Constants.cameraNear", frame.near());
        floats("Constants.cameraFar", frame.far());
        floats("Constants.cameraFOV", frame.fov());
        floats("Constants.cameraAspectRatio", frame.aspect());
        // no value marks a pixel without motion
        floats("Constants.motionVectorsInvalidValue", Float.MAX_VALUE);
        flag("Constants.depthInverted", frame.depthInverted());
        flag("Constants.cameraMotionIncluded", true);
        flag("Constants.motionVectors3D", false);
        flag("Constants.reset", frame.reset());
        flag("Constants.orthographicProjection", false);
        flag("Constants.motionVectorsDilated", false);
        flag("Constants.motionVectorsJittered", frame.motionJittered());
        floats("Constants.minRelativeLinearDepthObjectSeparation", 40.0F);
        return THREE_POINTERS.call(function("slSetConstants"), constants, token, viewport);
    }

    private static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    private void matrix(String field, float[] rows) {
        if (rows.length != 16) throw new IllegalArgumentException(field + " takes sixteen floats");
        floats(field, rows);
    }

    private void floats(String field, float... values) {
        long address = constants + SlLayout.offset(field);
        for (int index = 0; index < values.length; index++) memPutFloat(address + index * 4L, values[index]);
    }

    private void flag(String field, boolean value) {
        memPutByte(constants + SlLayout.offset(field), value ? TRUE : FALSE);
    }

    /**
     * Names the frame's inputs. Each stays as it is until the frame is presented; a tag with no image withdraws
     * its buffer. {@code command} is the frame's command buffer.
     */
    @Override
    public int tag(long token, long command, List<Tag> tags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long array = memAddress(stack.calloc(8, TAG.size() * tags.size()));
            for (int index = 0; index < tags.size(); index++) {
                Tag tag = tags.get(index);
                long address = array + (long) index * TAG.size();
                TAG.init(address);
                memPutAddress(address + SlLayout.offset("ResourceTag.resource"),
                        tag.image() == null ? NULL : resource(stack, tag.image()));
                memPutInt(address + SlLayout.offset("ResourceTag.type"), tag.buffer());
                memPutInt(address + SlLayout.offset("ResourceTag.lifecycle"), VALID_UNTIL_PRESENT);
                // sl::Extent: top, left, width, height
                long extent = address + SlLayout.offset("ResourceTag.extent");
                memPutInt(extent + 8, tag.width());
                memPutInt(extent + 12, tag.height());
            }
            return TAGS.call(function("slSetTagForFrame"), token, viewport, array, tags.size(), command);
        }
    }

    private static long resource(MemoryStack stack, Image image) {
        long address = memAddress(stack.calloc(8, RESOURCE.size()));
        RESOURCE.init(address);
        // type stays sl::ResourceType::eTex2d, zero
        memPutAddress(address + SlLayout.offset("Resource.native"), image.image());
        memPutAddress(address + SlLayout.offset("Resource.view"), image.view());
        memPutInt(address + SlLayout.offset("Resource.state"), image.layout());
        memPutInt(address + SlLayout.offset("Resource.width"), image.width());
        memPutInt(address + SlLayout.offset("Resource.height"), image.height());
        memPutInt(address + SlLayout.offset("Resource.nativeFormat"), image.format());
        memPutInt(address + SlLayout.offset("Resource.mipLevels"), 1);
        memPutInt(address + SlLayout.offset("Resource.arrayLayers"), 1);
        memPutInt(address + SlLayout.offset("Resource.usage"), image.usage());
        return address;
    }

    /** Turns Frame Generation on or off, from the presenting thread; it takes effect at the next present. */
    @Override
    public int generation(int mode, int framesToGenerate) {
        OPTIONS.init(options);
        memPutInt(options + SlLayout.offset("DLSSGOptions.mode"), mode);
        memPutInt(options + SlLayout.offset("DLSSGOptions.numFramesToGenerate"), framesToGenerate);
        memPutInt(options + SlLayout.offset("DLSSGOptions.flags"), RETAIN_RESOURCES_WHEN_OFF);
        memPutByte(options + SlLayout.offset("DLSSGOptions.bReserved15"), INVALID);
        long set = feature(FRAME_GENERATION, "slDLSSGSetOptions");
        return set == NULL ? FEATURE_MISSING : TWO_POINTERS.call(set, viewport, options);
    }

    /** Frame Generation's state since the last ask, or null when Streamline won't say. */
    @Override
    public GenerationState generationState() {
        STATE.init(state);
        long get = feature(FRAME_GENERATION, "slDLSSGGetState");
        if (get == NULL || THREE_POINTERS.call(get, viewport, state, NULL) != OK) return null;
        return new GenerationState(memGetInt(state + SlLayout.offset("DLSSGState.status")),
                memGetInt(state + SlLayout.offset("DLSSGState.minWidthOrHeight")),
                memGetInt(state + SlLayout.offset("DLSSGState.numFramesActuallyPresented")),
                memGetInt(state + SlLayout.offset("DLSSGState.numFramesToGenerateMax")),
                memGetLong(state + SlLayout.offset("DLSSGState.estimatedVRAMUsageInBytes")));
    }

    /** slReflexGetState, read down to one figure; null when Reflex's plugin isn't running or won't say. */
    public ReflexLatency reflexLatency() {
        long get = feature(REFLEX, "slReflexGetState");
        if (get == NULL) return null;
        // the layout file gives the array's length beside its offset
        int count = SlLayout.offset("ReflexState.frameReportCount");
        long reports = reflexState + SlLayout.offset("ReflexState.frameReport");
        long reports2 = reflexState + SlLayout.offset("ReflexState.frameReport2");
        // every struct in the state carries its own header, as the C++ constructor writes them
        REFLEX_STATE.init(reflexState);
        for (int index = 0; index < count; index++) {
            REFLEX_REPORT.init(reports + (long) index * REFLEX_REPORT.size());
            REFLEX_REPORT_2.init(reports2 + (long) index * REFLEX_REPORT_2.size());
        }
        if (POINTER.call(get, reflexState) != OK) return null;
        int timed = 0;
        long total = 0;
        for (int index = 0; index < count; index++) {
            long report = reports + (long) index * REFLEX_REPORT.size();
            long start = memGetLong(report + SlLayout.offset("ReflexReport.simStartTime"));
            long end = memGetLong(report + SlLayout.offset("ReflexReport.gpuRenderEndTime"));
            if (start == 0 || end <= start) continue;
            timed++;
            total += end - start;
        }
        boolean lowLatency = memGetByte(reflexState + SlLayout.offset("ReflexState.lowLatencyAvailable")) != 0;
        return new ReflexLatency(lowLatency, timed, timed == 0 ? 0 : total / timed);
    }

    /** Frees what Frame Generation holds for the viewport, for a long time off. */
    public int freeResources() {
        return NUMBER_POINTER.call(function("slFreeResources"), FRAME_GENERATION, viewport);
    }

    /** sl::Result as the header names it. */
    public static String result(int code) {
        return code >= 0 && code < RESULTS.length ? RESULTS[code] : "sl::Result " + code;
    }

    static void check(String step, int result) {
        if (result != OK) throw new IllegalStateException(step + " failed: " + result(result));
    }

    private long function(String name) {
        return functions.computeIfAbsent(name, key -> {
            long address = library.getFunctionAddress(key);
            if (address == NULL) throw new IllegalStateException("Streamline has no " + key);
            return address;
        });
    }

    /**
     * A plugin's function, which Streamline hands out while the plugin runs; NULL for a plugin that didn't start
     * on the device or was unloaded, remembered until a plugin loads or unloads.
     */
    private long feature(int feature, String name) {
        Long known = pluginFunctions.get(name);
        if (known != null) return known;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long out = memAddress(stack.callocPointer(1));
            int result = NUMBER_TWO_POINTERS.call(function("slGetFeatureFunction"), feature,
                    memAddress(stack.UTF8(name)), out);
            long address = result == OK ? memGetAddress(out) : NULL;
            pluginFunctions.put(name, address);
            return address;
        }
    }

    /**
     * The functions of Reflex's plugins that Streamline doesn't hand out, once the device is made: a plugin that
     * fails to start there is gone, though Streamline called it supported before.
     */
    public List<String> missingReflexFunctions() {
        List<String> missing = new ArrayList<>();
        if (feature(REFLEX, "slReflexSleep") == NULL) missing.add("slReflexSleep");
        if (feature(REFLEX, "slReflexSetOptions") == NULL) missing.add("slReflexSetOptions");
        if (feature(PCL, "slPCLSetMarker") == NULL) missing.add("slPCLSetMarker");
        return missing;
    }

    /** As {@link #missingReflexFunctions}, for the Frame Generation plugin. */
    public List<String> missingGenerationFunctions() {
        List<String> missing = new ArrayList<>();
        if (feature(FRAME_GENERATION, "slDLSSGSetOptions") == NULL) missing.add("slDLSSGSetOptions");
        if (feature(FRAME_GENERATION, "slDLSSGGetState") == NULL) missing.add("slDLSSGGetState");
        return missing;
    }

    private long own(int bytes) {
        return own(memCalloc(bytes));
    }

    private long own(ByteBuffer buffer) {
        owned.add(buffer);
        return memAddress(buffer);
    }

    /** slShutdown, before the device and instance go; the interposer stays loaded, since its threads may linger. */
    @Override
    public void close() {
        if (!initialised) return;
        initialised = false;
        NO_ARGUMENTS.call(function("slShutdown"));
        functions.clear();
        pluginFunctions.clear();
        for (ByteBuffer buffer : owned) memFree(buffer);
        owned.clear();
    }
}
