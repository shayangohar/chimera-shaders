// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.system.MemoryUtil.memPutLong;
import static org.lwjgl.system.MemoryUtil.nmemCallocChecked;
import static org.lwjgl.system.MemoryUtil.nmemFree;
import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_TIMEOUT;

/**
 * AMD's swapchain (ffx_api_framegeneration_vk.h), which shows generated frames between the game's. Its handle is
 * AMD's own object: only AMD's functions may take it.
 */
final class FsrSwapchain {
    /** Struct types. */
    static final long CREATE = 0x00040001;
    private static final long FUNCTIONS = 0x00040005;
    private static final long WAIT_FOR_PRESENTS = 0x00040007;
    private static final long VERSION = 0x0004000a;
    /** FFX_FRAMEGENERATION_SWAPCHAIN_VK_VERSION, the header's 4.0.0, whatever version then runs. */
    private static final int HEADER_VERSION = 4 << 22;
    static final int CREATE_BYTES = 248;
    static final int VERSION_BYTES = 24;
    static final int FUNCTIONS_BYTES = 72;
    static final int WAIT_BYTES = 16;

    private final FsrApi api;
    private final FsrApi.Version version;
    private final long device;
    /** The structs the context was made from and its handle, which ffx_api.h asks to outlive it. */
    private long descriptions;
    private long context;
    private long handle;
    private long destroy;
    private long images;
    private long acquire;
    private long present;

    private FsrSwapchain(FsrApi api, FsrApi.Version version, long device) {
        this.api = api;
        this.version = version;
        this.device = device;
    }

    /**
     * Makes the swapchain {@code info} describes on a surface without one, presenting from {@code queues}. A failure
     * leaves none: AMD ends its own where it refuses, and from then on this does.
     */
    static FsrSwapchain create(FsrApi api, FsrApi.Version version, FsrGame game, FsrQueues queues,
            VkSwapchainCreateInfoKHR info) {
        FsrSwapchain made = new FsrSwapchain(api, version, game.device());
        made.descriptions = nmemCallocChecked(1, CREATE_BYTES + VERSION_BYTES + FsrApi.OVERRIDE_BYTES + Long.BYTES);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long versions = made.descriptions + CREATE_BYTES;
            long handleOut = versions + VERSION_BYTES + FsrApi.OVERRIDE_BYTES;
            memPutLong(handleOut, NULL);
            long next = FsrApi.override(versions + VERSION_BYTES, NULL, version);
            next = new FsrStruct(versions, VERSION_BYTES, VERSION, next).number(HEADER_VERSION).address();
            made.context = api.create(creation(made.descriptions, next, game, handleOut, info,
                    new long[] {game.queue(), queues.compute().of(game), queues.present().of(game),
                            queues.acquire().of(game)},
                    new int[] {game.family(), queues.compute().family(), queues.present().family(),
                            queues.acquire().family()}));
            made.handle = memGetLong(handleOut);
            made.findFunctions(stack);
            return made;
        } catch (RuntimeException failure) {
            made.close();
            throw failure;
        }
    }

    /**
     * Writes ffxCreateContextDescFrameGenerationSwapChainVK, whose queues are the game's, for compute, to present on
     * and to acquire on. AMD submits to them unguarded: only the render thread uses the game's, and only AMD the rest.
     */
    static long creation(long address, long next, FsrGame game, long handleOut, VkSwapchainCreateInfoKHR info,
            long[] queues, int[] families) {
        FsrStruct struct = new FsrStruct(address, CREATE_BYTES, CREATE, next)
                .pointer(game.physicalDevice()).pointer(game.device()).pointer(handleOut)
                .pointer(NULL).bytes(info.address(), VkSwapchainCreateInfoKHR.SIZEOF);
        for (int queue = 0; queue < queues.length; queue++) {
            struct.pointer(queues[queue]).number(families[queue]).pointer(NULL);
        }
        return struct.address();
    }

    private void findFunctions(MemoryStack stack) {
        FsrStruct struct = new FsrStruct(stack.ncalloc(8, 1, FUNCTIONS_BYTES), FUNCTIONS_BYTES, FUNCTIONS, NULL);
        for (int function = 0; function < 7; function++) struct.pointer(NULL);
        long found = struct.address();
        api.query("the swapchain's functions", context, found);
        destroy = memGetAddress(found + 24);
        images = memGetAddress(found + 32);
        acquire = memGetAddress(found + 40);
        present = memGetAddress(found + 48);
    }

    /** The VkSwapchainKHR the game holds. */
    long handle() {
        return handle;
    }

    int images(long countOut, long imagesOut) {
        return JNI.callPJPPI(device, handle, countOut, imagesOut, images);
    }

    /** AMD's count of images taken and shown can stay out of step; the swapchain made for this answer starts anew. */
    int acquire(long timeout, long semaphore, long fence, long indexOut) {
        int result = JNI.callPJJJJPI(device, handle, timeout, semaphore, fence, indexOut, acquire);
        return result == VK_NOT_READY ? KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR : result;
    }

    /** AMD passes on what its own acquire of the window's image said, where it drops a frame without a fault. */
    int present(long queue, long presentInfo) {
        int result = JNI.callPPI(queue, presentInfo, present);
        return result == VK_NOT_READY || result == VK_TIMEOUT ? VK_SUCCESS : result;
    }

    /** Waits until AMD's threads have shown every frame they hold. */
    void waitForPresents() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            api.dispatch(context, new FsrStruct(stack.ncalloc(8, 1, WAIT_BYTES), WAIT_BYTES, WAIT_FOR_PRESENTS, NULL)
                    .address());
        }
    }

    FsrApi.Version version() {
        return version;
    }

    /** Ends the context, then the swapchain, which outlives it, in AMD's order. */
    void close() {
        if (context != NULL) api.destroy(context);
        context = NULL;
        if (handle != NULL && destroy != NULL) JNI.callPJPPV(device, handle, NULL, NULL, destroy);
        handle = NULL;
        if (descriptions != NULL) nmemFree(descriptions);
        descriptions = NULL;
    }
}
