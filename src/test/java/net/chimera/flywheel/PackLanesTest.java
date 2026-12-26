// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.material.WriteMask;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.chimera.flywheel.vanilla.GameModelMaterial;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.shaderpack.MixinBytecode;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** Block geometry draws under a pack as Iris draws moving blocks. */
final class PackLanesTest {
    private static final Material SOLID = SimpleMaterial.builder().build();
    private static final Material GLASS = SimpleMaterial.builder().transparency(Transparency.ORDER_INDEPENDENT).build();
    private static final Material CHEST = SimpleMaterial.builder()
            .texture(ResourceLocation.withDefaultNamespace("textures/atlas/chest.png")).build();

    @Test
    void blockGeometryIsTestedAtATenthAsIrisTestsMovingBlocks() {
        assertTrue(PackLanes.blockGeometry(SOLID) && PackLanes.blockGeometry(GLASS));
        assertEquals(0.1F, PackLanes.alphaReference(Family.BLOCK, SOLID));
        assertEquals(0.1F, PackLanes.alphaReference(Family.BLOCK, GLASS));
        assertEquals(0.5F, PackLanes.alphaReference(Family.BLOCK,
                SimpleMaterial.builderOf(SOLID).cutout(CutoutShaders.HALF).build()));
        assertEquals(0.1F, PackLanes.alphaReference(Family.SHADOW_ENTITIES, SOLID), "a solid caster");
        assertEquals(0.0F, PackLanes.alphaReference(Family.SHADOW_ENTITIES, GLASS), "a see-through caster");
    }

    @Test
    void theTerrainLanesTestAsTerrainDoes() {
        assertEquals(0.0F, PackLanes.alphaReference(Family.TERRAIN, SOLID));
        assertEquals(0.0F, PackLanes.alphaReference(Family.WATER, GLASS));
        assertEquals(0.1F, PackLanes.alphaReference(Family.TERRAIN,
                SimpleMaterial.builderOf(SOLID).cutout(CutoutShaders.ONE_TENTH).build()), "a cutout block");
    }

    @Test
    void shadowTerrainCastsAsTerrainShadowsAre() {
        assertTrue(PackLanes.terrain(Family.SHADOW_TERRAIN));
        assertEquals(0.1F, PackLanes.alphaReference(Family.SHADOW_TERRAIN, SOLID), "the opaque and cutout layers");
        assertEquals(0.0F, PackLanes.alphaReference(Family.SHADOW_TERRAIN, GLASS), "the translucent layer");
    }

    @Test
    void anEntityModelKeepsItsOwnCutout() {
        assertFalse(PackLanes.blockGeometry(CHEST));
        assertEquals(0.0F, PackLanes.alphaReference(Family.BLOCK, CHEST));
    }

    /** Create's parts on that atlas are block geometry. */
    @Test
    void aGameModelOnTheBlockAtlasIsNoBlockGeometry() {
        Material bell = new GameModelMaterial(SimpleMaterial.builder());
        assertTrue(PackLanes.gameModel(bell));
        assertFalse(PackLanes.blockGeometry(bell));
        assertEquals(0.0F, PackLanes.alphaReference(Family.BLOCK, bell), "vanilla draws it solid");
        assertFalse(PackLanes.gameModel(CHEST));
        assertFalse(bell.ambientOcclusion(), "blocks beside it do not darken vanilla's");
        assertEquals(Program.BLOCK_ENTITY, PackLanes.program(bell));
        assertEquals(Program.BLOCK_ENTITY, PackLanes.program(CHEST), "another mod's part");
        Material ingot = new GameModelMaterial(SimpleMaterial.builder().transparency(Transparency.TRANSLUCENT),
                Program.ENTITY_TRANSLUCENT, null);
        assertEquals(Program.ENTITY_TRANSLUCENT, PackLanes.program(ingot));
        assertFalse(PackLanes.seeThrough(ingot), "drawn with the solids, though the game blends it");
    }

    /**
     * A pack with only shadow and post passes installs shadow lanes and none to draw the level's instances with, which
     * once turned instancing off.
     */
    @Test
    void aPackDrawsInstancesOnlyWithALaneThatServesThemAll() throws IOException {
        VulkanDrawer.SOLIDS.forEach(group -> assertTrue(group.lanes().contains(VulkanDrawer.STAND_IN)));
        var drawer = MixinBytecode.nativeClass("net/chimera/flywheel/VulkanDrawer");
        List<String> asked = calls(MixinBytecode.instructionsThrough(drawer, "underPack")).toList();
        assertTrue(asked.contains("PackLanes.installed"), asked.toString());
    }

    /**
     * Such a pack still draws the shadows of instances: its load has to end, or new ones would hold up play, and its
     * see-through casters are drawn later.
     */
    @Test
    void aPackWithNoLaneForTheLevelStillHasItsLoadFollowed() throws IOException {
        var drawer = MixinBytecode.nativeClass("net/chimera/flywheel/VulkanDrawer");
        List<String> prepare = drawer.methods.stream().filter(method -> method.name.equals("prepare"))
                .flatMap(method -> calls(Arrays.asList(method.instructions.toArray()))).toList();
        int asked = prepare.indexOf("VulkanDrawer.underPack");
        assertTrue(prepare.subList(0, asked).containsAll(List.of("LoadWait.frame", "InstancedPasses.set")),
                prepare.toString());
        assertFalse(calls(MixinBytecode.instructionsThrough(drawer, "packLevel")).toList()
                .contains("PackLanes.installed"));
    }

    private static Stream<String> calls(List<AbstractInsnNode> instructions) {
        return instructions.stream().filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast)
                .map(call -> call.owner.substring(call.owner.lastIndexOf('/') + 1) + "." + call.name);
    }

    /** The rest keep the order they are listed in, as Flywheel's own translucent parts do. */
    @Test
    void orderIndependentPartsOfTheLevelBlendInDepthOrder() {
        assertTrue(PackLanes.layered(Family.COLORWHEEL_TRANSLUCENT, GLASS));
        assertFalse(PackLanes.layered(Family.WATER, GLASS), "only a pack with Colorwheel programs asks for it");
        assertFalse(PackLanes.layered(Family.COLORWHEEL_SHADOW_TRANSLUCENT, GLASS), "the shadow map keeps the nearest");
        assertFalse(PackLanes.layered(Family.COLORWHEEL_TRANSLUCENT, SOLID));
        assertFalse(PackLanes.layered(Family.COLORWHEEL_TRANSLUCENT,
                SimpleMaterial.builderOf(GLASS).transparency(Transparency.TRANSLUCENT).build()));
        assertFalse(PackLanes.layered(Family.COLORWHEEL_TRANSLUCENT,
                SimpleMaterial.builderOf(GLASS).writeMask(WriteMask.COLOR).build()), "it leaves the depth alone");
    }

    /** As ClrwlProgramId.fromTransparency picks, for every texture, on terrain inputs and with no alpha test. */
    @Test
    void aMaterialsTransparencyPicksItsColorwheelLane() {
        Material additive = SimpleMaterial.builderOf(SOLID).transparency(Transparency.ADDITIVE).build();
        Material glint = SimpleMaterial.builderOf(CHEST).transparency(Transparency.GLINT).build();
        assertEquals(Family.COLORWHEEL, PackLanes.colorwheelLane(CHEST, false));
        assertEquals(Family.COLORWHEEL_ADDITIVE, PackLanes.colorwheelLane(additive, false));
        assertEquals(Family.COLORWHEEL_GLINT, PackLanes.colorwheelLane(glint, false));
        assertEquals(Family.COLORWHEEL_TRANSLUCENT, PackLanes.colorwheelLane(GLASS, false));
        assertEquals(Family.COLORWHEEL_SHADOW, PackLanes.colorwheelLane(SOLID, true));
        assertEquals(Family.COLORWHEEL_SHADOW_GLINT, PackLanes.colorwheelLane(glint, true));
        assertEquals(Family.COLORWHEEL_SHADOW_TRANSLUCENT, PackLanes.colorwheelLane(GLASS, true));
        for (Family lane : Family.values()) {
            if (lane.colorwheel() == null) continue;
            assertEquals(lane, Family.of(lane.colorwheel()));
            assertTrue(PackLanes.terrain(lane), lane + " reads terrain inputs");
            assertEquals(0.0F, PackLanes.alphaReference(lane,
                    SimpleMaterial.builderOf(CHEST).cutout(CutoutShaders.HALF).build()), lane + " tests no alpha");
        }
    }
}
