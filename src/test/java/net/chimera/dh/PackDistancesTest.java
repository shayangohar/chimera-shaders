// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.core.api.external.methods.config.DhApiConfig;
import com.seibel.distanthorizons.core.config.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class PackDistancesTest {
    @AfterEach
    void distantHorizonsGoes() {
        DhApi.Delayed.configs = null;
        DhApi.Delayed.renderProxy = null;
    }

    @Test
    void theyAreDistantHorizonsOwnInBlocks() {
        DhApi.Delayed.configs = DhApiConfig.INSTANCE;
        DhApi.Delayed.renderProxy = (IDhApiRenderProxy) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IDhApiRenderProxy.class}, (proxy, method, arguments) -> {
                    assertEquals("getNearClipPlaneDistanceInBlocks", method.getName());
                    return 7.5F;
                });
        PackDistances distances = new PackDistances();
        assertEquals(7.5F, distances.nearPlane());
        int chunks = Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get();
        assertEquals(chunks * 16, distances.renderDistance());
    }
}
