// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.RenderedItemIds;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.armortrim.ArmorTrim;
import org.spongepowered.asm.mixin.Mixin;

/** Worn armour carries its item.properties id, and its trim trim_&lt;material&gt;'s, as in Iris. */
@Mixin(HumanoidArmorLayer.class)
public abstract class ChimeraHumanoidArmorLayerMixin {
    /** NeoForge's method, which vanilla's shorter one calls. */
    @WrapMethod(method = "renderArmorPiece(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/LivingEntity;"
            + "Lnet/minecraft/world/entity/EquipmentSlot;ILnet/minecraft/client/model/HumanoidModel;FFFFFF)V")
    private void chimera$armorId(PoseStack poses, MultiBufferSource buffers, LivingEntity wearer, EquipmentSlot slot,
                                 int light, HumanoidModel<?> model, float limbSwing, float limbSwingAmount,
                                 float partialTick, float age, float headYaw, float headPitch,
                                 Operation<Void> original) {
        Item item = wearer.getItemBySlot(slot).getItem();
        Runnable draw = () -> original.call(poses, buffers, wearer, slot, light, model, limbSwing, limbSwingAmount,
                partialTick, age, headYaw, headPitch);
        if (item instanceof ArmorItem) RenderedItemIds.withItem(item, draw);
        else draw.run();
    }

    @WrapMethod(method = "renderTrim(Lnet/minecraft/core/Holder;Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/item/armortrim/ArmorTrim;"
            + "Lnet/minecraft/client/model/Model;Z)V")
    private void chimera$trimId(Holder<ArmorMaterial> armor, PoseStack poses, MultiBufferSource buffers, int light,
                                ArmorTrim trim, Model model, boolean inner, Operation<Void> original) {
        RenderedItemIds.withItem("minecraft:trim_" + trim.material().value().assetName(),
                () -> original.call(armor, poses, buffers, light, trim, model, inner));
    }
}
