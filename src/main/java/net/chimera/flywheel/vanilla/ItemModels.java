// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Which items keep one shape follows Vanillin's ItemModels, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel.vanilla;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.chimera.mixin.ChimeraItemOverridesAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.MultiPartBakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.model.data.ModelData;

/** Item stacks as one mesh each, posed and coloured as the game draws them, where a stack keeps one shape. */
final class ItemModels {
    /** What the game asks to pick a model that, with nobody holding the stack, it answers the same every time. */
    private static final Set<String> STEADY = Set.of("lefthanded", "cooldown", "damaged", "damage", "trim_type",
            "custom_model_data", "pull", "pulling", "brushing", "filled", "charged", "firework", "broken", "cast",
            "blocking", "throwing", "level", "tooting");
    private static final RendererReloadCache<Key, Optional<Model>> MODELS =
            new RendererReloadCache<>(key -> Optional.ofNullable(bake(key)));
    private static final RendererReloadCache<BakedModel, IntList> TINTS = new RendererReloadCache<>(ItemModels::tints);
    private static final RendererReloadCache<TextureAtlasSprite, Boolean> BLENDED =
            new RendererReloadCache<>(ItemModels::blended);

    /** @param colours one for each of the model's {@link #TINTS} */
    private record Key(BakedModel model, Item item, IntList colours, ItemDisplayContext context) {
    }

    /** @param baked what the game asks about the shape */
    record Shape(Model model, BakedModel baked) {
    }

    private ItemModels() {
    }

    /**
     * The shape of {@code stack}, or null for one the game must draw: a glint, a map, a clock, a renderer of its own,
     * a see-through texture or another mod's kind of model.
     */
    static Shape of(ItemStack stack, ItemDisplayContext context, Level level, int seed) {
        if (stack.isEmpty() || stack.hasFoil() || stack.getItem() instanceof MapItem || stack.is(Items.TRIDENT)
                || stack.is(Items.SPYGLASS)) {
            return null;
        }
        Minecraft game = Minecraft.getInstance();
        ItemRenderer renderer = game.getItemRenderer();
        if (!steady(renderer.getItemModelShaper().getItemModel(stack))) return null;
        BakedModel model = renderer.getModel(stack, level, null, seed);
        if (!steady(model)) return null;
        IntList colours = new IntArrayList();
        TINTS.get(model).forEach(tint -> colours.add(game.getItemColors().getColor(stack, tint)));
        return MODELS.get(new Key(model, stack.getItem(), colours, context)).map(made -> new Shape(made, model))
                .orElse(null);
    }

    private static boolean steady(BakedModel model) {
        Class<?> kind = model.getClass();
        if (model.isCustomRenderer() || kind != SimpleBakedModel.class && kind != MultiPartBakedModel.class
                && kind != WeightedBakedModel.class) {
            return false;
        }
        for (ResourceLocation asked : ((ChimeraItemOverridesAccessor) model.getOverrides()).chimera$properties()) {
            if (!asked.getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE) || !STEADY.contains(asked.getPath())) {
                return false;
            }
        }
        return true;
    }

    private static IntList tints(BakedModel model) {
        IntList tints = new IntArrayList();
        for (BakedQuad quad : quads(model)) {
            if (quad.isTinted() && !tints.contains(quad.getTintIndex())) tints.add(quad.getTintIndex());
        }
        return tints;
    }

    /** In the order and with the seed ItemRenderer asks for them. */
    private static List<BakedQuad> quads(BakedModel model) {
        RandomSource random = RandomSource.create();
        List<BakedQuad> quads = new ArrayList<>();
        for (Direction side : Direction.values()) {
            random.setSeed(42);
            quads.addAll(model.getQuads(null, side, random, ModelData.EMPTY, null));
        }
        random.setSeed(42);
        quads.addAll(model.getQuads(null, null, random, ModelData.EMPTY, null));
        return quads;
    }

    private static Model bake(Key key) {
        ItemStack stack = new ItemStack(key.item);
        PoseStack poses = new PoseStack();
        BakedModel posed = ClientHooks.handleCameraTransforms(poses, key.model, key.context, false);
        poses.translate(-0.5F, -0.5F, -0.5F);
        boolean cull = !(key.item instanceof BlockItem block && (block.getBlock() instanceof HalfTransparentBlock
                || block.getBlock() instanceof StainedGlassPaneBlock));
        List<RenderType> types = posed.getRenderTypes(stack, cull);
        if (types.size() != 1 || posed.getRenderPasses(stack, cull).size() != 1) return null;
        boolean translucent = types.get(0) == Sheets.translucentCullBlockSheet();
        if (!translucent && types.get(0) != Sheets.cutoutBlockSheet()) return null;

        IntList tints = TINTS.get(key.model);
        ModelRecorder recorder = new ModelRecorder();
        for (BakedQuad quad : quads(posed)) {
            int colour = quad.isTinted() ? key.colours.getInt(tints.indexOf(quad.getTintIndex())) : -1;
            if (translucent && (FastColor.ARGB32.alpha(colour) != 255 || BLENDED.get(quad.getSprite()))) return null;
            recorder.putBulkData(poses.last(), quad, FastColor.ARGB32.red(colour) / 255F,
                    FastColor.ARGB32.green(colour) / 255F, FastColor.ARGB32.blue(colour) / 255F,
                    FastColor.ARGB32.alpha(colour) / 255F, 0, OverlayTexture.NO_OVERLAY, true);
        }
        return recorder.model(new GameModelMaterial(SimpleMaterial.builder().cutout(CutoutShaders.ONE_TENTH)
                .mipmap(false).transparency(translucent ? Transparency.TRANSLUCENT : Transparency.OPAQUE),
                translucent ? Program.ENTITY_TRANSLUCENT : Program.ENTITY, key.item));
    }

    /** Whether any pixel is neither clear nor solid. */
    private static boolean blended(TextureAtlasSprite sprite) {
        NativeImage image = sprite.contents().getOriginalImage();
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int alpha = image.getPixelRGBA(x, y) >>> 24;
                if (alpha != 0 && alpha != 255) return true;
            }
        }
        return false;
    }
}
