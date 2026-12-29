// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteTicker;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.spongepowered.asm.mixin.transformer.meta.MixinProxy;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Reads vanilla's sprite tickers and tells them from other mods'. By reflection: their classes are package-private,
 * and the compiler named the field that leads to them, not alike in every NeoForge build.
 */
final class VanillaTickers {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final String CONTENTS = SpriteContents.class.getName();
    /** The class TextureAtlasSprite.createTicker returns. */
    private static final String ATLAS_TICKER = TextureAtlasSprite.class.getName() + "$1";

    /** Set once looked for; null then where the game's tickers can't be stood in for. */
    private static VanillaTickers found;
    private static boolean sought;

    private final Class<?> tickerType = type("$Ticker");
    private final Class<?> animationType = type("$AnimatedTexture");
    private final Class<?> interpolationType = type("$InterpolationData");
    private final Field entry = field(tickerType, "frame");
    private final Field elapsed = field(tickerType, "subFrame");
    private final Field animation = field(tickerType, "animationInfo");
    private final Field interpolation = field(tickerType, "interpolationData");
    private final Field entries = field(animationType, "frames");
    private final Field columns = field(animationType, "frameRowSize");
    private final Field frame = field(type("$FrameInfo"), "index");
    private final Field time = field(type("$FrameInfo"), "time");
    private final Field animated = field(SpriteContents.class, "animatedTexture");
    private final Field wrapped;
    private final Field sprite;

    /** @throws ReflectiveOperationException where the game's classes aren't as expected */
    VanillaTickers() throws ReflectiveOperationException {
        Class<?> atlasTicker = Class.forName(ATLAS_TICKER, false, SpriteContents.class.getClassLoader());
        wrapped = field(atlasTicker, SpriteTicker.class);
        sprite = field(atlasTicker, TextureAtlasSprite.class);
    }

    /** Null, with the reason logged once, where vanilla's animation is out of reach or another mod has changed it. */
    static VanillaTickers get() {
        if (sought) return found;
        sought = true;
        try {
            VanillaTickers tickers = new VanillaTickers();
            String foreign = tickers.foreignMixin();
            if (foreign == null) found = tickers;
            else LOGGER.info("[chimera] animated textures stay on the CPU for {}", foreign);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LOGGER.warn("[chimera] animated textures stay on the CPU", failure);
        }
        return found;
    }

    private static Class<?> type(String inner) throws ReflectiveOperationException {
        return Class.forName(CONTENTS + inner, false, SpriteContents.class.getClassLoader());
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Field field(Class<?> owner, Class<?> type) throws ReflectiveOperationException {
        for (Field field : owner.getDeclaredFields()) {
            if (field.getType() != type) continue;
            field.setAccessible(true);
            return field;
        }
        throw new NoSuchFieldException(owner.getName() + " has no " + type.getSimpleName());
    }

    /** The mixin of a mod other than VulkanMod and Chimera in vanilla's animation, which only the CPU would run. */
    String foreignMixin() {
        for (Class<?> type : List.of(tickerType, animationType, interpolationType)) {
            for (Method method : type.getDeclaredMethods()) {
                MixinMerged merged = method.getAnnotation(MixinMerged.class);
                // an accessor changes nothing
                if (merged == null || method.isAnnotationPresent(MixinProxy.class)) continue;
                if (!merged.mixin().startsWith("net.vulkanmod.") && !merged.mixin().startsWith("net.chimera.mixin.")) {
                    return merged.mixin();
                }
            }
        }
        return null;
    }

    /** Whether the contents have an animation of vanilla's own. */
    boolean animates(SpriteContents contents) {
        try {
            Object animation = contents.getClass() == SpriteContents.class ? animated.get(contents) : null;
            return animation != null && animation.getClass() == animationType;
        } catch (IllegalAccessException failure) {
            return false;
        }
    }

    /**
     * The sprite an atlas ticker animates; null where any part of it is a mod's own, or its images don't hold every
     * frame, or the atlas has no exact place for one of its levels.
     */
    AnimatedSprite read(TextureAtlasSprite.Ticker source, int atlasLevels) throws ReflectiveOperationException {
        if (source.getClass() != wrapped.getDeclaringClass()) return null;
        Object ticker = wrapped.get(source);
        if (ticker == null || ticker.getClass() != tickerType) return null;
        Object shownFrames = animation.get(ticker);
        Object blended = interpolation.get(ticker);
        TextureAtlasSprite placed = (TextureAtlasSprite) sprite.get(source);
        SpriteContents contents = placed.contents();
        if (contents.getClass() != SpriteContents.class || shownFrames.getClass() != animationType
                || blended != null && blended.getClass() != interpolationType) {
            return null;
        }
        List<?> shown = (List<?>) entries.get(shownFrames);
        int[] frames = new int[shown.size()];
        int[] times = new int[shown.size()];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = frame.getInt(shown.get(i));
            times[i] = time.getInt(shown.get(i));
        }
        AnimatedSprite read = new AnimatedSprite(source, ticker, placed.getX(), placed.getY(), contents.width(),
                contents.height(), contents.byMipLevel,
                AnimatedSprite.levels(contents.width(), contents.height(), contents.byMipLevel.length),
                columns.getInt(shownFrames), frames, times, blended != null, entry.getInt(ticker),
                elapsed.getInt(ticker));
        return read.levels() <= atlasLevels && placed(read) && complete(read) ? read : null;
    }

    /** Whether the sprite starts on a texel in each of its levels, so that no two sprites share one. */
    private static boolean placed(AnimatedSprite sprite) {
        int step = (1 << sprite.levels() - 1) - 1;
        return sprite.levels() > 0 && (sprite.x() & step) == 0 && (sprite.y() & step) == 0;
    }

    private static boolean complete(AnimatedSprite sprite) {
        for (int time : sprite.times()) {
            if (time < 1 || sprite.interpolated() && time > SpriteShader.MOST_TICKS) return false;
        }
        for (int level = 0; level < sprite.levels(); level++) {
            NativeImage image = sprite.images()[level];
            if (image.format() != NativeImage.Format.RGBA) return false;
            for (int frame : sprite.frames()) {
                if (SpriteLayout.frameX(sprite, frame, level) + (sprite.width() >> level) > image.getWidth()
                        || SpriteLayout.frameY(sprite, frame, level) + (sprite.height() >> level)
                                > image.getHeight()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Sets the vanilla ticker's counters, for it to go on from there. */
    void handBack(AnimatedSprite sprite, int entry, int elapsed) throws ReflectiveOperationException {
        this.entry.setInt(sprite.ticker(), entry);
        this.elapsed.setInt(sprite.ticker(), elapsed);
    }
}
