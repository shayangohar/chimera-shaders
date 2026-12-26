// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToIntFunction;

import static org.lwjgl.system.APIUtil.apiClosureRet;
import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetByte;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutInt;
import static org.lwjgl.system.MemoryUtil.memPutLong;
import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.system.libffi.LibFFI.FFI_DEFAULT_ABI;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_NATIVE_WINDOW_IN_USE_KHR;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * AMD's frame generation library and a window, without either. The library answers as its 3.1.7 swapchain does, which
 * won't name its version, and refuses the call a test picks; the window holds one swapchain at a time, as Windows'
 * does, and only the one who made it can end it.
 */
final class FakeAmd implements FsrApi.Library, FsrGame, AutoCloseable {
    /** AMD's swapchain, which is no Vulkan handle. */
    static final long AMDS = 0xA3D;
    private static final int REFUSED = 6;

    /** One of AMD's own swapchain functions, handed out by address. */
    private static final class Function extends Callback implements CallbackI {
        private final FFICIF cif;
        private final ToIntFunction<long[]> body;
        private final int arguments;

        private Function(FFICIF cif, int arguments, ToIntFunction<long[]> body) {
            super(cif);
            this.cif = cif;
            this.arguments = arguments;
            this.body = body;
        }

        static Function of(int arguments, ToIntFunction<long[]> body) {
            FFIType[] types = new FFIType[arguments];
            Arrays.fill(types, ffi_type_pointer);
            return new Function(apiCreateCIF(FFI_DEFAULT_ABI, ffi_type_uint32, types), arguments, body);
        }

        @Override
        public FFICIF getCallInterface() {
            return cif;
        }

        @Override
        public void callback(long ret, long args) {
            long[] values = new long[arguments];
            for (int index = 0; index < arguments; index++) {
                values[index] = memGetLong(memGetAddress(args + 8L * index));
            }
            apiClosureRet(ret, body.applyAsInt(values));
        }
    }

    /** Everything that happened, in order: AMD's calls and the window's. */
    final List<String> calls = new ArrayList<>();
    /** The one of AMD's calls to refuse, counted from 0, or -1; and how many there were. */
    int refuse = -1;
    int count;
    /** The struct type refused. */
    long lastRefused;
    /** What AMD's own present and acquire answer. */
    int presents = VK_SUCCESS;
    int acquires = VK_SUCCESS;
    /** Who holds the window: "game", "amd", or null. */
    String holder;
    /** Whether AMD's threads run, and how many of its contexts stand. */
    boolean generating;
    int contexts;
    /** Whether AMD refused to switch generation off, after which only its swapchain's end stops the threads. */
    private boolean stuck;
    /** Whether the graphics card won't say its name. */
    boolean nameless;
    /** What broke a rule of Vulkan's or AMD's. */
    final List<String> faults = new ArrayList<>();
    /** The game's latest swapchain. */
    private long handles = 0x10;
    /** The versions offered, the newest first. */
    private final String[] versions;

    private final Function create = Function.of(5, unused -> 0);
    private final Function destroy = Function.of(4, args -> {
        calls.add("amd ends its swapchain");
        generating = stuck = false;
        holder = null;
        return 0;
    });
    private final Function images = Function.of(4, args -> 0);
    private final Function acquire = Function.of(6, args -> acquires);
    private final Function present = Function.of(2, args -> {
        calls.add(generating ? "present with a generated frame" : "present");
        return presents;
    });

    FakeAmd(String... versions) {
        this.versions = versions;
    }

    @Override
    public int call(String function, long context, long desc) {
        long type = desc == NULL ? 0 : memGetLong(desc);
        if (function.equals("ffxDestroyContext")) {
            contexts--;
            return 0;
        }
        // what only the log asks
        if (type == 0x6) return REFUSED;
        if (type == 0x7) return 0;
        if (count++ == refuse) {
            calls.add("refused " + Long.toHexString(type));
            lastRefused = type;
            stuck = function.equals("ffxConfigure") && memGetByte(desc + 56) == 0;
            return REFUSED;
        }
        switch (function) {
            case "ffxCreateContext" -> {
                if (type == FsrSwapchain.CREATE) {
                    if (holder != null) return 3;
                    holder = "amd";
                    memPutLong(memGetAddress(desc + 32), AMDS);
                }
                calls.add(type == FsrSwapchain.CREATE ? "amd swapchain" : "amd generator");
                contexts++;
                memPutAddress(context, 0xC0 + contexts);
            }
            case "ffxQuery" -> query(type, desc);
            case "ffxConfigure" -> generating = memGetByte(desc + 56) != 0;
            default -> { }
        }
        return 0;
    }

    private void query(long type, long desc) {
        if (type == 0x4) {
            memPutLong(memGetAddress(desc + 32), versions.length);
            for (int index = 0; index < versions.length; index++) {
                memPutLong(memGetAddress(desc + 40) + 8L * index, index + 1);
                memPutAddress(memGetAddress(desc + 48) + 8L * index, memAddress(memUTF8(versions[index])));
            }
        } else {
            long at = desc + 16;
            for (Function function : List.of(create, destroy, images, acquire, present)) {
                memPutAddress(at, function.address());
                at += 8;
            }
        }
    }

    @Override
    public long device() {
        return 1;
    }

    @Override
    public long physicalDevice() {
        return 2;
    }

    @Override
    public long queue() {
        return 3;
    }

    @Override
    public int family() {
        return 0;
    }

    @Override
    public long queue(int family, int index) {
        return 100L * family + index;
    }

    @Override
    public int createSwapchain(long createInfo, long swapchainOut) {
        // Vulkan's own takes over from the one it is given
        if (holder != null && (!holder.equals("game")
                || VkSwapchainCreateInfoKHR.create(createInfo).oldSwapchain() != handles)) {
            faults.add("a second swapchain on the window, beside " + holder + "'s");
            return VK_ERROR_NATIVE_WINDOW_IN_USE_KHR;
        }
        holder = "game";
        calls.add("game swapchain");
        memPutLong(swapchainOut, ++handles);
        return VK_SUCCESS;
    }

    @Override
    public void destroySwapchain(long swapchain) {
        if (swapchain == AMDS || !"game".equals(holder)) faults.add("Vulkan was to end " + swapchain);
        if (swapchain == handles) holder = null;
    }

    @Override
    public int images(long swapchain, long countOut, long imagesOut) {
        return VK_SUCCESS;
    }

    @Override
    public int acquire(long swapchain, long timeout, long semaphore, long fence, long indexOut) {
        if (swapchain == AMDS) faults.add("Vulkan was given AMD's swapchain");
        memPutInt(indexOut, 0);
        return VK_SUCCESS;
    }

    @Override
    public int present(long queue, long presentInfo) {
        if (!"game".equals(holder)) faults.add("Vulkan was to present " + holder + "'s swapchain");
        calls.add("game present");
        return VK_SUCCESS;
    }

    @Override
    public int waitIdle() {
        // AMD's threads present on a queue of their own, which Vulkan's wait may not overlap
        if (generating && !stuck) faults.add("the device was waited for while AMD's threads run");
        calls.add("idle");
        return VK_SUCCESS;
    }

    @Override
    public String card() {
        if (nameless) throw new IllegalStateException("no name");
        return "no card";
    }

    @Override
    public FsrApi.Device library() {
        return new FsrApi.Device(1, 2, 3);
    }

    @Override
    public void close() {
        for (Function function : List.of(create, destroy, images, acquire, present)) function.free();
    }
}
