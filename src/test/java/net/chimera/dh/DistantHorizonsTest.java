// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiAfterDhInitEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DistantHorizonsTest {
    /** VulkanMod drops the draws of Distant Horizons' own engine, and some of its set-up could fail. */
    @Test
    void anotherEngineIsNeverAskedToDraw() {
        List<String> asked = new ArrayList<>();
        DistantHorizons.register();
        DhApi.Delayed.renderProxy = (IDhApiRenderProxy) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IDhApiRenderProxy.class}, (proxy, method, arguments) -> {
                    asked.add(method.getName() + Arrays.toString(arguments));
                    return null;
                });
        DhApi.events.fireAllEvents(DhApiAfterDhInitEvent.class, null);
        assertEquals(List.of("setUseDhRenderInjections[false]"), asked);
        DhApiRenderParam param = new DhApiRenderParam();
        param.renderDefinition = new FormatOnly(EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE);
        assertTrue(DhApi.events.fireAllEvents(DhApiBeforeRenderEvent.class, param), "cancelled");
    }
}
