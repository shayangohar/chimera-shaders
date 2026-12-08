// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui.options;

import net.chimera.shaderpack.options.OptionEditor;
import net.minecraft.client.gui.Font;

import java.util.Map;

/**
 * What every cell of the settings reads and calls; {@code dlssValues} holds the options DLSS sets for the loaded
 * pack, which the cells show greyed out.
 */
record OptionContext(OptionEditor editor, OptionText text, Font font, OptionOverlay overlay, SliderControl sliders,
                     Actions actions, Map<String, String> dlssValues) {
    /** The screen-level actions a cell or header button can start. */
    interface Actions {
        void openPage(String id);

        void back();

        /** Every option to its default, applied at once. */
        void reset();

        void importSettings();

        void exportSettings();
    }
}
