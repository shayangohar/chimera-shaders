// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.dlss.NativeCall;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.vulkan.VkDevice;

import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;

/** AMD's FSR API (ffx_api.h) on one Vulkan device: four functions over structs that name their type. */
final class FsrApi {
    /** Struct types: ffx_api.h, ffx_api_vk.h and ffx_upscale.h. */
    private static final long GET_VERSIONS = 0x4;
    private static final long OVERRIDE_VERSION = 0x5;
    private static final long BACKEND_VK = 0x01000003;
    static final long UPSCALE = 0x00010000;
    /** VkDeviceContext: the device, the physical device and vkGetDeviceProcAddr. */
    private static final int DEVICE_BYTES = 24;
    static final int BACKEND_BYTES = 40;
    static final int OVERRIDE_BYTES = 24;
    static final int VERSIONS_BYTES = 56;
    /** More than the library's three and a driver's one. */
    private static final int MOST_VERSIONS = 16;

    private static final NativeCall CREATE = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer);
    private static final NativeCall CALL = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer);

    /** An upscaler the library offers on this device, such as 3.1.6; a name ending in * is the driver's own. */
    record Version(long id, String name) {}

    private final SharedLibrary loader;
    private final VkDevice device;

    private FsrApi(SharedLibrary loader, VkDevice device) {
        this.loader = loader;
        this.device = device;
    }

    /** Loads AMD's {@code libraries}, the loader first in the list, from {@code folder} for {@code device}. */
    static FsrApi load(Path folder, List<FsrLibraries.Library> libraries, VkDevice device) throws IOException {
        SharedLibrary loader = null;
        for (FsrLibraries.Library library : libraries.reversed()) loader = load(folder.resolve(library.name()));
        return new FsrApi(loader, device);
    }

    /**
     * Loads {@code file}, and refuses where the process already has another library of its name: AMD's loader would
     * take that one, or one beside the running program, before its neighbour, the only one that was checked.
     */
    private static SharedLibrary load(Path file) throws IOException {
        String name = file.getFileName().toString();
        SharedLibrary library;
        try {
            library = apiCreateLibrary(file.toString());
        } catch (UnsatisfiedLinkError failure) {
            // LWJGL names the whole path, and with it the player
            throw new IOException(failure.getMessage().replace(file.toString(), name));
        }
        if (WinBase.GetModuleHandle(name) != library.address()) {
            library.free();
            throw new IOException("the game already runs another " + name);
        }
        return library;
    }

    /** The upscalers that run on the device, the newest first. */
    List<Version> versions() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer count = stack.longs(MOST_VERSIONS);
            LongBuffer ids = stack.callocLong(MOST_VERSIONS);
            PointerBuffer names = stack.callocPointer(MOST_VERSIONS);
            PointerBuffer context = stack.pointers(device.address(), device.getPhysicalDevice().address(),
                    device.getCapabilities().vkGetDeviceProcAddr);
            query("the version list", new FsrStruct(stack.ncalloc(8, 1, VERSIONS_BYTES), VERSIONS_BYTES, GET_VERSIONS,
                    NULL).word(UPSCALE).pointer(memAddress(context)).pointer(memAddress(count))
                    .pointer(memAddress(ids)).pointer(memAddress(names)).address());
            List<Version> versions = new ArrayList<>();
            for (int index = 0; index < count.get(0); index++) {
                versions.add(new Version(ids.get(index), memUTF8(names.get(index))));
            }
            return versions;
        }
    }

    /** Writes ffxCreateBackendVKDesc, the device a context runs on, at {@code address}. */
    long backend(long address, long next) {
        return new FsrStruct(address, BACKEND_BYTES, BACKEND_VK, next).pointer(device.address())
                .pointer(device.getPhysicalDevice().address()).pointer(device.getCapabilities().vkGetDeviceProcAddr)
                .address();
    }

    /** Writes ffxOverrideVersion, which holds a context to one of {@link #versions}, at {@code address}. */
    static long override(long address, long next, Version version) {
        return new FsrStruct(address, OVERRIDE_BYTES, OVERRIDE_VERSION, next).word(version.id()).address();
    }

    /** Makes a context from the struct chain at {@code desc}, which must outlive it. */
    long create(long desc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer context = stack.callocPointer(1);
            check("context creation", CREATE.call(function("ffxCreateContext"), memAddress(context), desc, NULL));
            return context.get(0);
        }
    }

    /** Destroys the context; a failure only leaks it, so nothing is thrown into the frame that retires it. */
    void destroy(long context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            CALL.call(function("ffxDestroyContext"), memAddress(stack.pointers(context)), NULL);
        }
    }

    void dispatch(long context, long desc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check("dispatch", CALL.call(function("ffxDispatch"), memAddress(stack.pointers(context)), desc));
        }
    }

    /** A query that needs no context; {@code what} names it in a failure. */
    void query(String what, long desc) {
        check(what, CALL.call(function("ffxQuery"), NULL, desc));
    }

    private long function(String name) {
        long address = loader.getFunctionAddress(name);
        if (address == NULL) throw new IllegalStateException("AMD's loader has no " + name);
        return address;
    }

    /** Throws for any FfxApiReturnCodes but FFX_API_RETURN_OK. */
    private static void check(String step, int result) {
        if (result == 0) return;
        throw new IllegalStateException("FSR's " + step + " failed: " + switch (result) {
            case 1 -> "an error";
            case 2 -> "unknown struct type";
            case 3 -> "Vulkan or the effect failed";
            case 4 -> "no provider";
            case 5 -> "out of memory";
            case 6 -> "bad parameter";
            case 7 -> "the provider is too old for the struct";
            default -> "code " + result;
        });
    }
}
