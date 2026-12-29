// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.dlss.Dlss;
import net.chimera.framegen.FrameGeneration;
import net.chimera.upscale.Upscaler;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** DLSS's hooks into VulkanMod's start and end: the instance extensions, and NGX's and Streamline's shutdown. */
@Mixin(value = Vulkan.class, remap = false)
public abstract class ChimeraDlssMixin {
    /** Adds NGX's instance extensions; new names live on createInstance's stack frame, which outlasts the call. */
    @ModifyArg(
            method = "createInstance",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VkInstanceCreateInfo;ppEnabledExtensionNames("
                            + "Lorg/lwjgl/PointerBuffer;)Lorg/lwjgl/vulkan/VkInstanceCreateInfo;"),
            index = 0,
            require = 1
    )
    private static PointerBuffer chimera$addNgxInstanceExtensions(PointerBuffer extensions) {
        List<String> ngx = Dlss.instanceExtensions();
        Set<String> names = new HashSet<>();
        for (int index = extensions.position(); index < extensions.limit(); index++) {
            names.add(extensions.getStringUTF8(index));
        }
        List<String> added = ngx.stream().filter(name -> !names.contains(name)).toList();
        Dlss.madeWith(names);
        Dlss.madeWith(added);
        if (added.isEmpty()) return extensions;
        MemoryStack stack = MemoryStack.stackGet();
        PointerBuffer withNgx = stack.mallocPointer(extensions.remaining() + added.size());
        for (int index = extensions.position(); index < extensions.limit(); index++) {
            withNgx.put(extensions.get(index));
        }
        added.forEach(name -> withNgx.put(stack.UTF8(name)));
        return withNgx.flip();
    }

    /**
     * Shuts NGX down after the last frame ops have released every DLSS instance, then Streamline, whose swapchain
     * is gone by now, while the device still lives.
     */
    @Inject(method = "cleanUp", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/vulkan/device/DeviceManager;destroy()V"), require = 1)
    private static void chimera$shutDownNgx(CallbackInfo info) {
        Upscaler.shutdown();
        FrameGeneration.shutdown();
    }
}
