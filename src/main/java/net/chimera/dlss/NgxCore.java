// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.system.SharedLibrary;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memCalloc;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memUTF16;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_float;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_sint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint64;

/**
 * The driver's NGX core. Its exports take the core's own signatures, which the SDK's static library wraps: the SDK
 * version comes before the feature info.
 */
public final class NgxCore {
    static final int RESULT_SUCCESS = 0x1;
    static final int RESULT_NOT_IMPLEMENTED = 0xBAD00012;
    /** NVSDK_NGX_Version_API of SDK 310.9.16: app logging callbacks, several GPUs. */
    static final int SDK_VERSION = 0x15;

    private static final long HKEY_LOCAL_MACHINE = 0xFFFFFFFF80000002L;
    private static final int RRF_RT_REG_SZ = 0x2;
    private static final int REG_SZ = 1;
    /** KMTQAITYPE_QUERYREGISTRY, D3DKMTQueryAdapterInfo's read of a driver registry value. */
    private static final int QUERY_REGISTRY = 48;
    /** D3DDDI_QUERYREGISTRY_INFO: its fixed part, then room for a MAX_PATH string. */
    private static final int REGISTRY_QUERY_BYTES = 552 + 260 * 2;
    private static final int ADAPTER_INFO_BYTES = 20;
    /** The values under the display driver's service key that NVIDIA's loader asks each adapter for first. */
    private static final List<String> SERVICE_KEY_VALUES = List.of("Parameters\\NGXCore\\NGXPath",
            "NGXCore\\NGXPath");
    /** The keys NVIDIA's loader reads, in its order, when no adapter answers. */
    private static final List<String[]> CORE_PATH_KEYS = List.of(
            new String[] {"System\\CurrentControlSet\\Services\\nvlddmkm\\Parameters\\NGXCore", "NGXPath"},
            new String[] {"System\\CurrentControlSet\\Services\\nvlddmkm\\NGXCore", "NGXPath"},
            new String[] {"SOFTWARE\\NVIDIA Corporation\\Global\\NGXCore", "FullPath"});

    private static final NativeCall REG_GET_VALUE = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_uint32, ffi_type_pointer, ffi_type_pointer, ffi_type_pointer);
    static final NativeCall POINTER_TO_INT = NativeCall.returningInt(ffi_type_pointer);
    private static final NativeCall INSTANCE_EXTENSIONS = NativeCall.returningInt(ffi_type_pointer,
            ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall DEVICE_EXTENSIONS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall REQUIRED_EXTENSIONS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall FEATURE_REQUIREMENTS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall INIT = NativeCall.returningInt(ffi_type_pointer, ffi_type_sint32,
            ffi_type_pointer, ffi_type_pointer, ffi_type_pointer, ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_pointer, ffi_type_sint32, ffi_type_pointer);
    private static final NativeCall SHUTDOWN = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall CREATE_FEATURE = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_sint32, ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall EVALUATE_FEATURE = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer, ffi_type_pointer);
    static final NativeCall PARAMETER_SET_INT = NativeCall.returningVoid(ffi_type_pointer, ffi_type_pointer,
            ffi_type_sint32);
    static final NativeCall PARAMETER_SET_WORD = NativeCall.returningVoid(ffi_type_pointer, ffi_type_pointer,
            ffi_type_uint64);
    static final NativeCall PARAMETER_SET_FLOAT = NativeCall.returningVoid(ffi_type_pointer, ffi_type_pointer,
            ffi_type_float);
    static final NativeCall PARAMETER_GET = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer);

    public final Path path;
    private final SharedLibrary library;
    private final Map<String, Long> functions = new ConcurrentHashMap<>();

    private NgxCore(Path path, SharedLibrary library) {
        this.path = path;
        this.library = library;
    }

    /** Loads the core the installed driver ships; throws IllegalStateException when there is none, as on AMD. */
    public static NgxCore load() {
        try {
            if (Platform.get() == Platform.LINUX) return new NgxCore(Path.of("libnvidia-ngx.so.1"),
                    apiCreateLibrary("libnvidia-ngx.so.1"));
            if (Platform.get() != Platform.WINDOWS) throw new IllegalStateException("NGX needs Windows or Linux");
            Path core = windowsCorePath();
            return new NgxCore(core, apiCreateLibrary(core.toString()));
        } catch (UnsatisfiedLinkError failure) {
            throw new IllegalStateException("no loadable NGX core: " + failure.getMessage(), failure);
        }
    }

    private static Path windowsCorePath() {
        Path core = firstCore(NgxCore::adapterCoreDirectories, NgxCore::registryCoreDirectories, Files::isRegularFile);
        if (core == null) throw new IllegalStateException("no NGX core in the driver's registry values");
        return core;
    }

    /**
     * The first core in the adapters' directories, then the registry's. A failed adapter lookup leaves the registry,
     * and a relative directory is skipped, since it would load a DLL from the game folder.
     */
    static Path firstCore(Supplier<List<String>> adapters, Supplier<List<String>> registry, Predicate<Path> exists) {
        List<String> directories = new ArrayList<>();
        try {
            directories.addAll(adapters.get());
        } catch (RuntimeException failure) {
            // the registry still names the core
        }
        directories.addAll(registry.get());
        for (String directory : directories) {
            Path folder = absolute(directory);
            if (folder == null) continue;
            for (String name : List.of("_nvngx.dll", "nvngx.dll")) {
                Path core = folder.resolve(name);
                if (exists.test(core)) return core;
            }
        }
        return null;
    }

    private static Path absolute(String directory) {
        try {
            Path folder = Path.of(directory);
            return folder.isAbsolute() ? folder : null;
        } catch (InvalidPathException unreadable) {
            return null;
        }
    }

    /** The core directories the display adapters' drivers name, read through the kernel as NVIDIA's loader does. */
    static List<String> adapterCoreDirectories() {
        SharedLibrary gdi = apiCreateLibrary("gdi32.dll");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long enumerate = gdi.getFunctionAddress("D3DKMTEnumAdapters2");
            long query = gdi.getFunctionAddress("D3DKMTQueryAdapterInfo");
            long close = gdi.getFunctionAddress("D3DKMTCloseAdapter");
            if (enumerate == NULL || query == NULL || close == NULL) return List.of();
            // D3DKMT_ENUMADAPTERS2: the count, then the adapter array; a first call with none gives the count
            ByteBuffer enumeration = stack.calloc(8, 16);
            if (POINTER_TO_INT.call(enumerate, memAddress(enumeration)) < 0) return List.of();
            ByteBuffer adapters = memCalloc(Math.max(1, enumeration.getInt(0)) * ADAPTER_INFO_BYTES);
            List<String> directories = new ArrayList<>();
            int count = 0;
            try {
                memPutAddress(memAddress(enumeration) + 8, memAddress(adapters));
                if (POINTER_TO_INT.call(enumerate, memAddress(enumeration)) < 0) return List.of();
                count = enumeration.getInt(0);
                for (int index = 0; index < count; index++) {
                    int adapter = adapters.getInt(index * ADAPTER_INFO_BYTES);
                    for (String value : SERVICE_KEY_VALUES) {
                        String directory = serviceKeyString(query, adapter, value, stack);
                        if (directory != null) directories.add(directory);
                    }
                }
                return directories;
            } finally {
                for (int index = 0; index < count; index++) {
                    POINTER_TO_INT.call(close, memAddress(stack.ints(adapters.getInt(index * ADAPTER_INFO_BYTES))));
                }
                memFree(adapters);
            }
        } finally {
            gdi.free();
        }
    }

    /** A string value under {@code adapter}'s driver service key, or null when it has none. */
    private static String serviceKeyString(long query, int adapter, String value, MemoryStack stack) {
        try (MemoryStack frame = stack.push()) {
            // D3DDDI_QUERYREGISTRY_INFO: a service-key REG_SZ named value, answered after a status at 540
            ByteBuffer info = frame.calloc(8, REGISTRY_QUERY_BYTES);
            for (int index = 0; index < value.length(); index++) info.putChar(8 + index * 2, value.charAt(index));
            info.putInt(528, REG_SZ);
            // D3DKMT_QUERYADAPTERINFO: adapter, query type, then the info and its size
            ByteBuffer arguments = frame.calloc(8, 24);
            arguments.putInt(0, adapter).putInt(4, QUERY_REGISTRY).putInt(16, REGISTRY_QUERY_BYTES);
            memPutAddress(memAddress(arguments) + 8, memAddress(info));
            if (POINTER_TO_INT.call(query, memAddress(arguments)) < 0 || info.getInt(540) != 0) return null;
            // read within the buffer: a value that fills it has no NUL
            String text = memUTF16(memAddress(info) + 544, (REGISTRY_QUERY_BYTES - 544) / 2);
            int end = text.indexOf('\0');
            return end < 0 ? text : text.substring(0, end);
        }
    }

    /** The core directories the driver's registry keys name, in NVIDIA's loader's order. */
    static List<String> registryCoreDirectories() {
        SharedLibrary advapi = apiCreateLibrary("advapi32.dll");
        try {
            long regGetValue = advapi.getFunctionAddress("RegGetValueW");
            List<String> directories = new ArrayList<>();
            for (String[] key : CORE_PATH_KEYS) {
                String directory = registryString(regGetValue, key[0], key[1]);
                if (directory != null) directories.add(directory);
            }
            return directories;
        } finally {
            advapi.free();
        }
    }

    private static String registryString(long regGetValue, String key, String value) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer data = stack.calloc(2, 2048);
            IntBuffer size = stack.ints(data.capacity());
            int status = REG_GET_VALUE.call(regGetValue, HKEY_LOCAL_MACHINE, memAddress(stack.UTF16(key)),
                    memAddress(stack.UTF16(value)), RRF_RT_REG_SZ, NULL, memAddress(data), memAddress(size));
            return status == 0 ? memUTF16(memAddress(data)) : null;
        }
    }

    /** An export's address, cached since evaluation runs every frame. */
    long function(String name) {
        return functions.computeIfAbsent(name, this::lookUp);
    }

    private long lookUp(String name) {
        long function = library.getFunctionAddress(name);
        if (function == NULL) throw new IllegalStateException(path + " lacks " + name);
        return function;
    }

    int instanceExtensions(long discovery, long count, long properties) {
        return INSTANCE_EXTENSIONS.call(function("NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements"),
                discovery, count, properties);
    }

    /** The legacy query, whose lists are C strings. */
    int requiredExtensions(long instanceCount, long instanceNames, long deviceCount, long deviceNames) {
        return REQUIRED_EXTENSIONS.call(function("NVSDK_NGX_VULKAN_RequiredExtensions"), instanceCount, instanceNames,
                deviceCount, deviceNames);
    }

    /** NVSDK_NGX_FeatureRequirement for {@code physical}, written to {@code out}; NGX needs no init for it. */
    int featureRequirements(long instance, long physical, long discovery, long out) {
        return FEATURE_REQUIREMENTS.call(function("NVSDK_NGX_VULKAN_GetFeatureRequirements"), instance, physical,
                discovery, out);
    }

    int deviceExtensions(long instance, long physical, long discovery, long count, long properties) {
        return DEVICE_EXTENSIONS.call(function("NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements"),
                instance, physical, discovery, count, properties);
    }

    int init(long projectId, long engineVersion, long dataPath, long instance, long physical, long device,
            long getInstanceProcAddr, long getDeviceProcAddr, long featureInfo) {
        return INIT.call(function("NVSDK_NGX_VULKAN_Init_ProjectID_Ext"), projectId, 0, engineVersion, dataPath,
                instance, physical, device, getInstanceProcAddr, getDeviceProcAddr, SDK_VERSION, featureInfo);
    }

    int capabilityParameters(long out) {
        return POINTER_TO_INT.call(function("NVSDK_NGX_VULKAN_GetCapabilityParameters"), out);
    }

    int allocateParameters(long out) {
        return POINTER_TO_INT.call(function("NVSDK_NGX_VULKAN_AllocateParameters"), out);
    }

    int destroyParameters(long parameters) {
        return POINTER_TO_INT.call(function("NVSDK_NGX_VULKAN_DestroyParameters"), parameters);
    }

    int createFeature(long device, long command, int feature, long parameters, long handleOut) {
        return CREATE_FEATURE.call(function("NVSDK_NGX_VULKAN_CreateFeature1"), device, command, feature,
                parameters, handleOut);
    }

    int evaluateFeature(long command, long handle, long parameters) {
        return EVALUATE_FEATURE.call(function("NVSDK_NGX_VULKAN_EvaluateFeature"), command, handle, parameters,
                NULL);
    }

    int releaseFeature(long handle) {
        return POINTER_TO_INT.call(function("NVSDK_NGX_VULKAN_ReleaseFeature"), handle);
    }

    /** Shuts NGX down on {@code device}; the core also writes how many devices it still serves. */
    int shutdown(long device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return SHUTDOWN.call(function("NVSDK_NGX_VULKAN_Shutdown1"), device, memAddress(stack.callocInt(1)));
        }
    }

    /** NVSDK_NGX_Result as its name, for the log. */
    static String result(int code) {
        if (code == RESULT_SUCCESS) return "Success";
        String[] failures = {"Fail", "FeatureNotSupported", "PlatformError", "FeatureAlreadyExists",
                "FeatureNotFound", "InvalidParameter", "ScratchBufferTooSmall", "NotInitialized",
                "UnsupportedInputFormat", "RWFlagMissing", "MissingInput", "UnableToInitializeFeature", "OutOfDate",
                "OutOfGPUMemory", "UnsupportedFormat", "UnableToWriteToAppDataPath", "UnsupportedParameter",
                "Denied", "NotImplemented"};
        int detail = code & 0xFFFFF;
        if ((code & 0xFFF00000) == 0xBAD00000 && detail < failures.length) return failures[detail];
        return "0x" + Integer.toHexString(code);
    }

    static boolean succeeded(int code) {
        return (code & 0xFFF00000) != 0xBAD00000;
    }
}
