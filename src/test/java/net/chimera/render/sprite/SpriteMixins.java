// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.testing.AppliedMixins;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Runs code against the game's sprite classes with VulkanMod's mixins in them, as the game has them. The code is a
 * class of this package, since it needs those copies of the classes. One a JVM, as {@link AppliedMixins} is.
 */
final class SpriteMixins {
    private static final List<String> OWN = List.of("net.minecraft.client.renderer.texture.",
            "com.mojang.blaze3d.platform.NativeImage", "net.vulkanmod.render.texture.SpriteInterpolation",
            "net.vulkanmod.mixin.texture.", "net.chimera.render.sprite.", "net.chimera.render.ChimeraTextures");
    private final ClassLoader loader;

    /** @param others mixins of a mod that has its own idea of animation */
    SpriteMixins(String... others) throws ReflectiveOperationException {
        List<String> mixins = new ArrayList<>();
        for (String name : List.of("MSpriteContents", "SpriteContentsAccessor", "SpriteTickerAccessor",
                "SpriteAnimatedTextureAccessor", "SpriteFrameInfoAccessor", "SpriteInterpolationMixin",
                "SpriteInterpolationImageAccessor", "image.MNativeImage", "image.NativeImageAccessor",
                "mip.MipmapGeneratorM")) {
            mixins.add("net.vulkanmod.mixin.texture." + name);
        }
        mixins.add("net.chimera.mixin.ChimeraAtlasAnimationMixin");
        mixins.addAll(List.of(others));
        loader = new AppliedMixins(mixins).loader(name -> OWN.stream().anyMatch(name::startsWith),
                Set.of());
        RenderSystem.initRenderThread();
    }

    void run(Class<? extends Runnable> scenario) throws ReflectiveOperationException {
        ((Runnable) make(scenario)).run();
    }

    @SuppressWarnings("unchecked")
    <T> void run(Class<? extends Consumer<T>> scenario, T argument) throws ReflectiveOperationException {
        ((Consumer<T>) make(scenario)).accept(argument);
    }

    private Object make(Class<?> scenario) throws ReflectiveOperationException {
        var constructor = loader.loadClass(scenario.getName()).getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }
}
