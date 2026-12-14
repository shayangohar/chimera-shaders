// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.chimera.shaderpack.TerrainMaterialPlan;
import net.chimera.shaderpack.TerrainVertexInputs;
import net.vulkanmod.render.vertex.VertexBuilder;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;

/**
 * VulkanMod's compressed terrain vertex writer, extended with the inputs the pack reads: mc_Entity and Iris's
 * mid-texture, mid-block and tangent attributes.
 */
public final class ChimeraExtVertexBuilder extends VertexBuilder.CompressedVertexBuilder {
    /** mc_Entity.y of a block model's quads, as Iris's MixinChunkMeshBuildTask passes to beginBlock. */
    public static final int BLOCK_RENDER_TYPE = 0;
    public static final int FLUID_RENDER_TYPE = 1;
    static final float LIGHT_BLOCK_INSET = 0.25F;
    /**
     * Iris normalises the zero-area face normal to NaN, which XHFPTerrainVertex stores as (0, 0) and the shader
     * decodes as +Z.
     */
    static final int LIGHT_BLOCK_NORMAL = ChimeraEntityVertexData.pack(0.0F, 0.0F, 1.0F, 0.0F);

    private final int vertexSize;
    /** Each input's byte offset, or -1 when the layout leaves it out. */
    private final int entityOffset;
    private final int midTexCoordOffset;
    private final int midBlockOffset;
    private final int tangentOffset;
    private int materialId = -1;
    private int renderType = BLOCK_RENDER_TYPE;
    private int blockEmission;
    private int blockX;
    private int blockY;
    private int blockZ;
    /** The voxel quad's at_midBlock keeps only the emission and its mc_midTexCoord is 0, as in Iris. */
    private boolean writingLightBlockQuad;
    private final long[] polygonPointers = new long[4];
    private final float[] polygonValues = new float[20];
    private final int[] polygonNormals = new int[4];
    private final float[] faceNormal = new float[3];
    private int polygonVertices;
    private long lastPointer;

    public ChimeraExtVertexBuilder() {
        this(TerrainMaterialPlan.legacy());
    }

    public ChimeraExtVertexBuilder(TerrainMaterialPlan materialPlan) {
        TerrainMaterialPlan plan = materialPlan == null ? TerrainMaterialPlan.legacy() : materialPlan;
        this.vertexSize = ChimeraVertexFormats.terrainFormat(plan).getVertexSize();
        int[] offsets = new int[TerrainVertexInputs.values().length];
        int offset = 16;
        for (TerrainVertexInputs input : TerrainVertexInputs.values()) {
            offsets[input.ordinal()] = plan.reads(input) ? offset : -1;
            if (plan.reads(input)) offset += 4;
        }
        this.entityOffset = offsets[TerrainVertexInputs.ENTITY.ordinal()];
        this.midTexCoordOffset = offsets[TerrainVertexInputs.MID_TEX_COORD.ordinal()];
        this.midBlockOffset = offsets[TerrainVertexInputs.MID_BLOCK.ordinal()];
        this.tangentOffset = offsets[TerrainVertexInputs.TANGENT.ordinal()];
    }

    /** As Iris's BlockContextHolder.setBlockData. */
    public void setBlockData(int materialId, int renderType, int emission) {
        this.materialId = materialId;
        this.renderType = renderType;
        this.blockEmission = emission;
    }

    /** at_midBlock points from each vertex to this block's centre. */
    public void setBlockPosition(int localX, int localY, int localZ) {
        this.blockX = localX;
        this.blockY = localY;
        this.blockZ = localZ;
    }

    /**
     * Iris's voxelizeLightBlocks quad (MixinChunkMeshBuildTask.iris$setLightBlock): four vertices at one point,
     * so it covers no pixel. Texture coordinates of 0 step down and wrap to the top word in
     * {@link #encodeTexture}, as Iris's do.
     */
    public void lightBlockQuad(long ptr, int materialId, int emission, int localX, int localY, int localZ) {
        setBlockData(materialId, BLOCK_RENDER_TYPE, emission);
        setBlockPosition(localX, localY, localZ);
        writingLightBlockQuad = true;
        int light = emission << 4 | emission << 20;
        for (int corner = 0; corner < 4; corner++) {
            vertex(ptr + (long) corner * vertexSize, localX + LIGHT_BLOCK_INSET, localY + LIGHT_BLOCK_INSET,
                    localZ + LIGHT_BLOCK_INSET, 0, 0.0F, 0.0F, light, LIGHT_BLOCK_NORMAL);
        }
        writingLightBlockQuad = false;
    }

    @Override
    public void vertex(long ptr, float x, float y, float z, int color,
                       float u, float v, int light, int packedNormal) {
        // a discontinuous pointer means the builder cleared or reallocated its buffer
        if (lastPointer != 0L && ptr != lastPointer + vertexSize) {
            polygonVertices = 0;
            Arrays.fill(polygonPointers, 0L);
        }
        lastPointer = ptr;
        super.vertex(ptr, x, y, z, color, u, v, light, packedNormal);
        // write every field, so a reused chunk builder leaves no stale data
        if (entityOffset >= 0) MemoryUtil.memPutInt(ptr + entityOffset, packEntity(materialId, renderType));
        if (midTexCoordOffset >= 0) MemoryUtil.memPutInt(ptr + midTexCoordOffset, 0);
        if (midBlockOffset >= 0) MemoryUtil.memPutInt(ptr + midBlockOffset, encodeMidBlock(x, y, z));
        // the fourth byte takes the quad tangent once the polygon closes
        if (tangentOffset >= 0) MemoryUtil.memPutInt(ptr + tangentOffset, packedNormal & 0x00FFFFFF);

        int index = polygonVertices++;
        if (index < 4) {
            polygonPointers[index] = ptr;
            int into = index * 5;
            polygonValues[into] = x;
            polygonValues[into + 1] = y;
            polygonValues[into + 2] = z;
            polygonValues[into + 3] = u;
            polygonValues[into + 4] = v;
            polygonNormals[index] = packedNormal;
        }
        if (polygonVertices == 4) {
            finishPolygon();
        }
    }

    @Override
    public int getStride() {
        return vertexSize;
    }

    private void finishPolygon() {
        float midU = 0.0F;
        float midV = 0.0F;
        for (int index = 0; index < 4; index++) {
            int into = index * 5;
            midU += polygonValues[into + 3];
            midV += polygonValues[into + 4];
        }
        midU = writingLightBlockQuad ? 0.0F : clamp01(midU * 0.25F);
        midV = writingLightBlockQuad ? 0.0F : clamp01(midV * 0.25F);
        for (int index = 0; index < 4; index++) {
            long ptr = polygonPointers[index];
            int into = index * 5;
            MemoryUtil.memPutShort(ptr + 12, encodeTexture(midU, polygonValues[into + 3]));
            MemoryUtil.memPutShort(ptr + 14, encodeTexture(midV, polygonValues[into + 4]));
        }
        finishMaterialAttributes(midU, midV);
        polygonVertices = 0;
        Arrays.fill(polygonPointers, 0L);
    }

    /**
     * As Iris's XHFPTerrainVertex: rounded to 1/32768 and stepped toward the centroid, bit 15 set for an upward
     * step. VulkanMod's own word truncates, which on an atlas wider than 1024 texels leaves a quad's low edge
     * on its sprite's boundary.
     */
    static short encodeTexture(float centroid, float coordinate) {
        boolean up = coordinate < centroid;
        int word = Math.round(coordinate * 32768.0F) + (up ? 1 : -1);
        return (short) (word & 0x7FFF | (up ? 0x8000 : 0));
    }

    private void finishMaterialAttributes(float midU, float midV) {
        for (int index = 0; index < 4; index++) {
            long ptr = polygonPointers[index];
            if (midTexCoordOffset >= 0) {
                MemoryUtil.memPutShort(ptr + midTexCoordOffset, (short) Math.round(midU * 32768.0F));
                MemoryUtil.memPutShort(ptr + midTexCoordOffset + 2, (short) Math.round(midV * 32768.0F));
            }
            int into = index * 5;
            if (midBlockOffset >= 0) MemoryUtil.memPutInt(ptr + midBlockOffset, encodeMidBlock(
                    polygonValues[into], polygonValues[into + 1], polygonValues[into + 2]));
        }
        if (tangentOffset >= 0) finishTangentFrame();
    }

    private void finishTangentFrame() {
        // Iris derives the normal from the diagonals; VulkanMod passes unscaled unit bytes, and none for fluids
        // a degenerate quad keeps the host's word
        if (ChimeraEntityVertexData.faceNormal(faceNormal,
                polygonValues[0], polygonValues[1], polygonValues[2],
                polygonValues[5], polygonValues[6], polygonValues[7],
                polygonValues[10], polygonValues[11], polygonValues[12],
                polygonValues[15], polygonValues[16], polygonValues[17])) {
            Arrays.fill(polygonNormals,
                    ChimeraEntityVertexData.pack(faceNormal[0], faceNormal[1], faceNormal[2], 0.0F));
        }
        // Iris's at_tangent comes from the quad's first triangle
        int firstNormal = polygonNormals[0];
        int tangent = ChimeraEntityVertexData.tangent(
                ChimeraEntityVertexData.unpack(firstNormal, 0),
                ChimeraEntityVertexData.unpack(firstNormal, 1),
                ChimeraEntityVertexData.unpack(firstNormal, 2), false,
                polygonValues[0], polygonValues[1], polygonValues[2], polygonValues[3], polygonValues[4],
                polygonValues[5], polygonValues[6], polygonValues[7], polygonValues[8], polygonValues[9],
                polygonValues[10], polygonValues[11], polygonValues[12], polygonValues[13], polygonValues[14]);
        for (int index = 0; index < 4; index++) {
            // the tangent frame goes in the normal's spare byte
            MemoryUtil.memPutInt(polygonPointers[index] + tangentOffset,
                    TerrainTangentCodec.encode(polygonNormals[index], tangent));
        }
    }

    /** Iris's mc_Entity word: the block id plus one, shifted up, and the fluid bit. */
    static int packEntity(int materialId, int renderType) {
        return (materialId + 1) << 1 | renderType & 1;
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    /**
     * Iris's computeMidBlock, from the block's position with its emission in the fourth byte. A centre taken
     * from the vertex would name the neighbour on +X, +Y and +Z faces, merging voxels in voxelising packs.
     */
    private int encodeMidBlock(float x, float y, float z) {
        if (writingLightBlockQuad) return packMidBlock(0, 0, 0, blockEmission);
        return packMidBlock(blockX + 0.5F - x, blockY + 0.5F - y, blockZ + 0.5F - z, blockEmission);
    }

    /** Iris's packMidBlock: the way to the block's centre in 1/64 blocks, a byte each, then the light emission. */
    public static int packMidBlock(float toCentreX, float toCentreY, float toCentreZ, int emission) {
        return midBlockOffset(toCentreX) | (midBlockOffset(toCentreY) << 8) | (midBlockOffset(toCentreZ) << 16)
                | (emission & 0xFF) << 24;
    }

    private static int midBlockOffset(float offset) {
        return (int) (offset * 64.0F) & 0xFF;
    }
}
