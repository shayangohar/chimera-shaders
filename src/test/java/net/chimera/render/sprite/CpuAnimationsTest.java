// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.testing.HeadlessHost;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertFalse;

final class CpuAnimationsTest {
    @Test
    void theSwitchLeavesTheAtlasAsItWas() throws Exception {
        HeadlessVulkan.assumeEnabled();
        System.setProperty("chimera.cpuAnimations", "true");
        SpriteMixins mixins = new SpriteMixins();
        try (var host = (AutoCloseable) mixins.make(HeadlessHost.class, "Chimera animations on the CPU")) {
            mixins.run(Switched.class, host);
        }
    }

    static final class Switched implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, SpriteScene::everyKind);
            assertFalse(AtlasStorage.writable(pair.mine.image()));
            pair.onCpu = pair.scene.tickers.size();
            pair.read = false;
            pair.frames(20);
            pair.compare("on the CPU");
            pair.end();
        }
    }
}
