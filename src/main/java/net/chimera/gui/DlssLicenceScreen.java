// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import net.chimera.dlss.DlssDownload;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** NVIDIA's terms for the DLSS library, which the player accepts before Chimera downloads it. */
final class DlssLicenceScreen extends ConfirmScreen {
    DlssLicenceScreen(BooleanConsumer accepted) {
        super(accepted, Component.translatable("options.chimera.dlss.library.title"),
                Component.translatable("options.chimera.dlss.library.terms"),
                Component.translatable("options.chimera.dlss.library.accept"), CommonComponents.GUI_CANCEL);
    }

    /** Accept, NVIDIA's licence page, and Cancel. */
    @Override
    protected void addButtons(int y) {
        int left = this.width / 2 - 155;
        addExitButton(Button.builder(this.yesButton, button -> this.callback.accept(true))
                .bounds(left, y, 120, 20).build());
        addExitButton(Button.builder(Component.translatable("options.chimera.dlss.library.read"),
                ConfirmLinkScreen.confirmLink(this, DlssDownload.LICENCE)).bounds(left + 125, y, 90, 20).build());
        addExitButton(Button.builder(this.noButton, button -> this.callback.accept(false))
                .bounds(left + 220, y, 90, 20).build());
    }
}
