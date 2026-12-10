// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import net.chimera.dlss.DlssDownload;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** NVIDIA's terms for its libraries, which the player accepts before Chimera downloads them. */
final class LicenceScreen extends ConfirmScreen {
    private final LibraryOption.Source source;

    LicenceScreen(LibraryOption.Source source, BooleanConsumer accepted) {
        super(accepted, Component.translatable(source.key()), Component.translatable(source.key() + ".terms"),
                Component.translatable(source.key() + ".accept"), CommonComponents.GUI_CANCEL);
        this.source = source;
    }

    /** Download, NVIDIA's licence page, and Cancel. */
    @Override
    protected void addButtons(int y) {
        int left = this.width / 2 - 155;
        addExitButton(Button.builder(this.yesButton, button -> this.callback.accept(true))
                .bounds(left, y, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(source.key() + ".read"),
                ConfirmLinkScreen.confirmLink(this, DlssDownload.LICENCE)).bounds(left + 105, y, 100, 20).build());
        addExitButton(Button.builder(this.noButton, button -> this.callback.accept(false))
                .bounds(left + 210, y, 100, 20).build());
    }
}
