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
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.system.MemoryUtil.memUTF8Safe;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;

/** AMD's FSR API (ffx_api.h) on one Vulkan device: five functions over structs that name their type. */
final class FsrApi {
    /** Struct types: ffx_api.h, ffx_api_vk.h and ffx_upscale.h. */
    private static final long GET_VERSIONS = 0x4;
    private static final long OVERRIDE_VERSION = 0x5;
    private static final long PROVIDER_VERSION = 0x6;
    private static final long GLOBAL_DEBUG = 0x7;
    private static final long BACKEND_VK = 0x01000003;
    static final long UPSCALE = 0x00010000;
    private static final long UPSCALE_REQUIREMENTS = 0x0001000a;
    /** VkDeviceContext: the device, the physical device and vkGetDeviceProcAddr. */
    private static final int DEVICE_BYTES = 24;
    static final int BACKEND_BYTES = 40;
    static final int OVERRIDE_BYTES = 24;
    static final int VERSIONS_BYTES = 56;
    static final int PROVIDER_BYTES = 32;
    static final int REQUIREMENTS_BYTES = 32;
    static final int MESSAGES_BYTES = 40;
    /** FFX_API_CONFIGURE_GLOBALDEBUG_LEVEL_WARNINGS: errors too. */
    private static final int WARNINGS = 2;
    /** FfxApiReturnCodes. */
    private static final String[] RESULTS = {"FFX_API_RETURN_OK", "FFX_API_RETURN_ERROR",
            "FFX_API_RETURN_ERROR_UNKNOWN_DESCTYPE", "FFX_API_RETURN_ERROR_RUNTIME_ERROR",
            "FFX_API_RETURN_NO_PROVIDER", "FFX_API_RETURN_ERROR_MEMORY", "FFX_API_RETURN_ERROR_PARAMETER",
            "FFX_API_RETURN_PROVIDER_NO_SUPPORT_NEW_DESCTYPE"};
    /** FfxApiQueryResourceIdentifiers. */
    private static final String[] INPUTS = {"colour", "depth", "motion", "exposure", "reactive mask",
            "transparency mask"};
    /** More than the library's three and a driver's one. */
    private static final int MOST_VERSIONS = 16;

    private static final String CREATE = "ffxCreateContext";
    private static final NativeCall THREE_POINTERS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer,
            ffi_type_pointer);
    private static final NativeCall TWO_POINTERS = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer);

    /** An upscaler the library offers on this device, such as 3.1.6; a name ending in * is the driver's own. */
    record Version(long id, String name) {
        private static final Pattern MAJOR = Pattern.compile("\\d+");

        /** 3 for 3.1.6, and 0 for a name without a number. */
        int major() {
            Matcher major = MAJOR.matcher(name);
            return major.find() ? Integer.parseInt(major.group()) : 0;
        }

        /** Whether the graphics driver brings it, not the library Chimera downloads. */
        boolean driversOwn() {
            return name.endsWith("*");
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** AMD's library refused a call; the message names its return code. */
    static final class Refusal extends IllegalStateException {
        Refusal(String message) {
            super(message);
        }
    }

    /** AMD's library, called by a function's name with the address that holds a context, or none, and a struct. */
    interface Library {
        /** The FfxApiReturnCodes. */
        int call(String function, long context, long desc);
    }

    /** A Vulkan device by its handles, and vkGetDeviceProcAddr. */
    record Device(long device, long physicalDevice, long procedures) {
        static Device of(VkDevice device) {
            return new Device(device.address(), device.getPhysicalDevice().address(),
                    device.getCapabilities().vkGetDeviceProcAddr);
        }
    }

    private final Library library;
    private final Device device;

    FsrApi(Library library, Device device) {
        this.library = library;
        this.device = device;
    }

    /** Loads AMD's {@code libraries}, the loader first in the list, from {@code folder} for {@code device}. */
    static FsrApi load(Path folder, List<FsrLibraries.Library> libraries, Device device) throws IOException {
        return new FsrApi(library(folder, libraries), device);
    }

    /** AMD's own {@link Library}. */
    static Library library(Path folder, List<FsrLibraries.Library> libraries) throws IOException {
        SharedLibrary last = null;
        for (FsrLibraries.Library library : libraries.reversed()) last = load(folder.resolve(library.name()));
        SharedLibrary loader = last;
        return (name, context, desc) -> call(loader, name, context, desc);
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
        return versions(UPSCALE);
    }

    /** What runs on the device of the contexts made from a struct of {@code type}, the newest first. */
    List<Version> versions(long type) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer count = stack.longs(MOST_VERSIONS);
            LongBuffer ids = stack.callocLong(MOST_VERSIONS);
            PointerBuffer names = stack.callocPointer(MOST_VERSIONS);
            PointerBuffer context = stack.pointers(device.device(), device.physicalDevice(), device.procedures());
            query("the version list", new FsrStruct(stack.ncalloc(8, 1, VERSIONS_BYTES), VERSIONS_BYTES, GET_VERSIONS,
                    NULL).word(type).pointer(memAddress(context)).pointer(memAddress(count))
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
        return new FsrStruct(address, BACKEND_BYTES, BACKEND_VK, next).pointer(device.device())
                .pointer(device.physicalDevice()).pointer(device.procedures()).address();
    }

    /** Writes ffxOverrideVersion, which holds a context to one of {@link #versions}, at {@code address}. */
    static long override(long address, long next, Version version) {
        return new FsrStruct(address, OVERRIDE_BYTES, OVERRIDE_VERSION, next).word(version.id()).address();
    }

    /**
     * Sends what the library of {@code effect} says of its contexts to the log, which its own structs have no field
     * for. As a question for the log alone, a refusal fails nothing.
     */
    void hearMessages(long effect) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            library.call("ffxConfigure", NULL, new FsrStruct(stack.ncalloc(8, 1, MESSAGES_BYTES), MESSAGES_BYTES,
                    GLOBAL_DEBUG, NULL).word(effect).pointer(FsrLog.INSTANCE.address()).number(WARNINGS).address());
        }
    }

    /** Makes a context from the struct chain at {@code desc}, which must outlive it. */
    long create(long desc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer context = stack.callocPointer(1);
            check("context creation", () -> library.call(CREATE, memAddress(context), desc));
            return context.get(0);
        }
    }

    /** Destroys the context; a failure only leaks it, so nothing is thrown into the frame that retires it. */
    void destroy(long context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            library.call("ffxDestroyContext", memAddress(stack.pointers(context)), NULL);
        }
    }

    void dispatch(long context, long desc) {
        check("dispatch", () -> dispatchResult(context, desc));
    }

    /** Dispatches; returns the FfxApiReturnCodes, for a call AMD itself makes. */
    int dispatchResult(long context, long desc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return library.call("ffxDispatch", memAddress(stack.pointers(context)), desc);
        }
    }

    void configure(long context, long desc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check("configuration", () -> library.call("ffxConfigure", memAddress(stack.pointers(context)), desc));
        }
    }

    /** A query that needs no context; {@code what} names it in a failure. */
    void query(String what, long desc) {
        check(what, () -> library.call("ffxQuery", NULL, desc));
    }

    void query(String what, long context, long desc) {
        check(what, () -> queryResult(context, desc));
    }

    /** The version {@code context} runs, in AMD's words, for the log; not every version of the library says. */
    String running(long context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long answer = new FsrStruct(stack.ncalloc(8, 1, PROVIDER_BYTES), PROVIDER_BYTES, PROVIDER_VERSION, NULL)
                    .word(0).pointer(NULL).address();
            int result = queryResult(context, answer);
            return result == 0 ? String.valueOf(memUTF8Safe(memGetAddress(answer + 24))) : unsaid(result);
        }
    }

    /** The inputs the upscaler {@code context} can't do without, and those it takes, for the log as well. */
    String inputs(long context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long answer = new FsrStruct(stack.ncalloc(8, 1, REQUIREMENTS_BYTES), REQUIREMENTS_BYTES,
                    UPSCALE_REQUIREMENTS, NULL).word(0).word(0).address();
            int result = queryResult(context, answer);
            return "needs " + (result != 0 ? unsaid(result)
                    : named(memGetLong(answer + 16)) + "; takes " + named(memGetLong(answer + 24)));
        }
    }

    private int queryResult(long context, long desc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return library.call("ffxQuery", memAddress(stack.pointers(context)), desc);
        }
    }

    /** What the log says where AMD's library won't: nothing asked for the log alone may fail what runs. */
    private static String unsaid(int result) {
        return "what AMD's library won't say (" + result(result) + ")";
    }

    static String named(long inputs) {
        return inputs == 0 ? "nothing" : IntStream.range(0, INPUTS.length).filter(bit -> (inputs & 1L << bit) != 0)
                .mapToObj(bit -> INPUTS[bit]).collect(Collectors.joining(", "));
    }

    /** Calls the loader's {@code name}; the two that take an allocator are given none. */
    private static int call(SharedLibrary loader, String name, long context, long desc) {
        long function = loader.getFunctionAddress(name);
        if (function == NULL) throw new IllegalStateException("AMD's loader has no " + name);
        return name.equals(CREATE) ? THREE_POINTERS.call(function, context, desc, NULL)
                : TWO_POINTERS.call(function, context, desc);
    }

    /** Throws where {@code call} returns any FfxApiReturnCodes but FFX_API_RETURN_OK, with what AMD said in it. */
    private static void check(String step, IntSupplier call) {
        FsrLog.INSTANCE.forget();
        int result = call.getAsInt();
        if (result == 0) return;
        String said = FsrLog.INSTANCE.lastError();
        throw new Refusal("FSR's " + step + " failed: " + result(result) + (said == null ? "" : " (" + said + ")"));
    }

    /** An FfxApiReturnCodes by AMD's name. */
    static String result(int code) {
        return code >= 0 && code < RESULTS.length ? RESULTS[code] : "FfxApiReturnCodes " + code;
    }
}
