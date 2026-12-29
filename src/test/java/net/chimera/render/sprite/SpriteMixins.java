// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.testing.AppliedMixins;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Runs code against the game, VulkanMod and Chimera with the mixins of the latter two for atlases in place, as the
 * game has them. The code is a class of Chimera's too, since it needs those copies of the classes. One a JVM, as
 * {@link AppliedMixins} is.
 */
final class SpriteMixins {
    private static final List<String> OWN = List.of("net.minecraft.", "com.mojang.blaze3d.", "com.mojang.math.",
            "net.neoforged.", "net.vulkanmod.", "net.chimera.");
    private static final List<String> VULKANMOD = List.of("render.RenderSystemMixin", "render.GlStateManagerM",
            "texture.MTextureUtil", "texture.MAbstractTexture", "texture.MSpriteContents",
            "texture.SpriteContentsAccessor", "texture.SpriteTickerAccessor", "texture.SpriteAnimatedTextureAccessor",
            "texture.SpriteFrameInfoAccessor", "texture.SpriteInterpolationMixin",
            "texture.SpriteInterpolationImageAccessor", "texture.image.MNativeImage",
            "texture.image.NativeImageAccessor", "texture.mip.MipmapGeneratorM");
    private static final List<String> CHIMERA = List.of("mixin.ChimeraAtlasAnimationMixin",
            "mixin.ChimeraAtlasStorageMixin", "mixin.ChimeraNativeImageAccessor", "testing.hooks.StitchedEventMixin");
    private final ClassLoader loader;

    /** @param others mixins of a mod that has its own idea of animation */
    SpriteMixins(String... others) throws ReflectiveOperationException {
        this(Set.of(), others);
    }

    /** @param absent classes that one of them names and that aren't there */
    SpriteMixins(Set<String> absent, String... others) throws ReflectiveOperationException {
        List<String> mixins = new ArrayList<>();
        VULKANMOD.forEach(name -> mixins.add("net.vulkanmod.mixin." + name));
        CHIMERA.forEach(name -> mixins.add("net.chimera." + name));
        mixins.addAll(List.of(others));
        loader = new AppliedMixins(mixins).loader(name -> OWN.stream().anyMatch(name::startsWith)
                && !name.startsWith(AppliedMixins.class.getName()), absent);
        loader.loadClass("com.mojang.blaze3d.systems.RenderSystem").getMethod("initRenderThread").invoke(null);
    }

    void run(Class<? extends Runnable> scenario) throws ReflectiveOperationException {
        ((Runnable) make(scenario)).run();
    }

    /** With an argument that {@link #make} made. */
    @SuppressWarnings("unchecked")
    void run(Class<? extends Consumer<?>> scenario, Object argument) throws ReflectiveOperationException {
        ((Consumer<Object>) make(scenario)).accept(argument);
    }

    /** Of the loader's copy of the class, so nothing here can name its type. */
    Object make(Class<?> type, Object... arguments) throws ReflectiveOperationException {
        for (var constructor : loader.loadClass(type.getName()).getDeclaredConstructors()) {
            if (constructor.getParameterCount() != arguments.length) continue;
            constructor.setAccessible(true);
            return constructor.newInstance(arguments);
        }
        throw new NoSuchMethodException(type.getName());
    }
}
