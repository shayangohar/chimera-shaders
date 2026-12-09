// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.gui.ShaderPackScreen;
import net.chimera.gui.TooltipFit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.vulkanmod.config.gui.VOptionScreen;
import net.vulkanmod.config.gui.util.VGuiConstants;
import net.vulkanmod.config.gui.widget.VAbstractWidget;
import net.vulkanmod.config.gui.widget.VButtonWidget;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * VulkanMod replaces Video Settings with its own screen, which has no place for Iris's Video Settings entry
 * point, so "Shader Packs..." goes at the bottom of its page column. Its tooltips are raised to fit the screen.
 */
@Mixin(value = VOptionScreen.class, remap = false)
public abstract class ChimeraVOptionScreenMixin extends Screen {
    @Shadow
    @Final
    private List<VButtonWidget> buttons;

    @Shadow
    private List<FormattedCharSequence> getWidgetTooltip(VAbstractWidget widget) {
        throw new AssertionError();
    }

    protected ChimeraVOptionScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "addButtonsWithSearchBar", at = @At("TAIL"), require = 1)
    private void chimera$addShaderPackButton(CallbackInfo callback) {
        VButtonWidget shaderPacks = new VButtonWidget(VOptionScreen.MARGIN,
                this.height - VGuiConstants.WIDGET_HEIGHT - 7, VGuiConstants.PAGE_BUTTON_WIDTH,
                VGuiConstants.WIDGET_HEIGHT, Component.translatable("options.chimera.shaderPackSelection"),
                button -> Minecraft.getInstance().setScreen(new ShaderPackScreen(this)));
        this.buttons.add(shaderPacks);
        this.addWidget(shaderPacks);
    }

    /** A narrow screen puts the tooltip in a short strip below the list; a long one would run off the bottom. */
    @ModifyArg(method = "render", at = @At(value = "INVOKE", target = "Lnet/vulkanmod/config/gui/VOptionScreen;"
            + "renderTooltip(Lnet/vulkanmod/config/gui/widget/VAbstractWidget;II)V"), index = 2, require = 1)
    private int chimera$keepTooltipOnScreen(VAbstractWidget widget, int x, int y) {
        return TooltipFit.top(y, getWidgetTooltip(widget).size(), this.height);
    }
}
