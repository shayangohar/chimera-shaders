// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiAntiAliasRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFogRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiSsaoRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTestTriangleRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiVanillaFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;

/** An engine that only says which format Distant Horizons' quad builder should write. */
final class FormatOnly extends AbstractDhApiRenderDefinition {
    private final EDhApiTerrainVertexFormat format;

    FormatOnly(EDhApiTerrainVertexFormat format) {
        this.format = format;
    }

    @Override
    public EDhApiTerrainVertexFormat getTerrainVertexFormat() {
        return format;
    }

    @Override
    public String getName() {
        return "format";
    }

    @Override
    public EDhApiDepthDirection getDepthDirection() {
        return EDhApiDepthDirection.REVERSE_Z;
    }

    @Override
    public EDhApiDepthRange getDepthRange() {
        return EDhApiDepthRange.ZERO_TO_POS_ONE;
    }

    @Override
    public EDhApiRenderingApi getRenderApi() {
        return EDhApiRenderingApi.OPEN_GL;
    }

    @Override
    public boolean isNativeRenderer() {
        return false;
    }

    @Override
    public IDhApiMetaRenderer getMetaRenderer() {
        return null;
    }

    @Override
    public IDhApiTerrainRenderer getTerrainRenderer() {
        return null;
    }

    @Override
    public IDhApiSsaoRenderer getSsaoRenderer() {
        return null;
    }

    @Override
    public IDhApiFogRenderer getFogRenderer() {
        return null;
    }

    @Override
    public IDhApiFarFadeRenderer getFarFadeRenderer() {
        return null;
    }

    @Override
    public IDhApiAntiAliasRenderer getAntiAliasRenderer() {
        return null;
    }

    @Override
    public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() {
        return null;
    }

    @Override
    public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() {
        return null;
    }

    @Override
    public IDhApiTestTriangleRenderer getTestTriangleRenderer() {
        return null;
    }

    @Override
    public IDhApiGenericRenderer getGenericRenderer() {
        return null;
    }

    @Override
    public IDhApiBlockTextureAtlas getTextureAtlasWrapper() {
        return null;
    }

    @Override
    public IDhApiVertexBufferWrapper createVboWrapper(String name) {
        return null;
    }

    @Override
    public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
        return null;
    }

    @Override
    public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
        return null;
    }
}
