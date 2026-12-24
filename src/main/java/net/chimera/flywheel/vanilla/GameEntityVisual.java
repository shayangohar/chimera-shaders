// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visual.DynamicVisual;
import dev.engine_room.flywheel.api.visual.EntityVisual;
import dev.engine_room.flywheel.api.visual.TickableVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.visual.AbstractVisual;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import dev.engine_room.flywheel.lib.visual.SimpleTickableVisual;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.chimera.sable.SableMod;
import net.chimera.sable.ShipPlace;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;

/**
 * An entity whose instances stand in for the game's renderer while it has nothing they lack: it does not glow, burn
 * or show a name, and {@link #update} finds a model for all of it. The game draws it the rest of the time, and until
 * the instances' programs do ({@link DrawnPrograms}).
 */
abstract class GameEntityVisual<T extends Entity> extends AbstractVisual
        implements EntityVisual<T>, SimpleTickableVisual, SimpleDynamicVisual {
    private static final boolean SHIPS = SableMod.supported();
    /** The entities the game leaves out. */
    private static final Set<Entity> CLAIMED = ConcurrentHashMap.newKeySet();
    protected final T entity;
    private final Matrix4f place = new Matrix4f();
    /** Those its instances draw with. */
    private final Set<Program> programs = EnumSet.noneOf(Program.class);
    /** Whether {@link #update} found instances for all of the entity. */
    private boolean complete;
    private boolean claimed;
    private boolean shown;
    /** Whether the instances need placing again, as they do once more after the entity stops. */
    private boolean moved;

    GameEntityVisual(VisualizationContext context, T entity, float partialTick) {
        super(context, entity.level(), partialTick);
        this.entity = entity;
    }

    /** Whether the game's renderer is to leave {@code entity} to its instances. */
    static boolean draws(Entity entity) {
        return CLAIMED.contains(entity);
    }

    /**
     * Brings the instances up to date, once a tick, calling {@link #moved} when they need placing again. False leaves
     * the entity to the game, and the instances as they were.
     */
    protected abstract boolean update();

    protected abstract void show(boolean shown);

    /** Places the instances from {@code place}, the entity's own position, which they may change. */
    protected abstract void place(Matrix4f place, float partialTick);

    /** Whether the game shows a name over the entity, which the crosshair may be on. */
    protected boolean named(boolean aimedAt) {
        return entity.shouldShowName() || aimedAt && entity.hasCustomName();
    }

    /** Draws the entity from the frame it is made in; for the end of the constructor. */
    protected final void start(float partialTick) {
        show(false);
        complete = update();
        if (!complete || !plain()) return;
        appear(partialTick);
        claim(DrawnPrograms.include(programs));
    }

    protected final void moved() {
        moved = true;
    }

    protected final boolean shown() {
        return shown;
    }

    protected final boolean claimed() {
        return claimed;
    }

    /** Tells what the instances are of, whenever that changes. */
    protected final void drawsWith(Model... models) {
        programs.clear();
        for (Model model : models) {
            for (Model.ConfiguredMesh mesh : model.meshes()) {
                if (mesh.material() instanceof GameModelMaterial game) programs.add(game.program());
            }
        }
    }

    protected final TransformedInstance instance(Model model) {
        return instancerProvider().instancer(InstanceTypes.TRANSFORMED, model).createInstance();
    }

    /** The light the game draws the entity in at {@code pos}. */
    protected final int lightAt(BlockPos pos) {
        return LightTexture.pack(level.getBrightness(LightLayer.BLOCK, pos),
                level.getBrightness(LightLayer.SKY, pos));
    }

    /** Whether the entity stands on a moving ship. */
    protected final boolean carried() {
        return SHIPS && ShipPlace.carries(entity);
    }

    @Override
    public void tick(TickableVisual.Context context) {
        complete = update();
    }

    @Override
    public void beginFrame(DynamicVisual.Context context) {
        boolean kept = SHIPS && ShipPlace.keeps(entity);
        boolean wanted = complete && plain() && (kept || inRange(context.camera().getPosition()));
        if (wanted) {
            if (!shown) appear(context.partialTick());
            else if (moved || kept || moves()) place(context.partialTick());
            claim(DrawnPrograms.include(programs));
        } else if (claimed) {
            // the game may have passed over the entity already this frame, so the instances stay for one more
            claim(false);
        } else if (shown) {
            shown = false;
            show(false);
        }
    }

    private boolean moves() {
        return entity.xOld != entity.getX() || entity.yOld != entity.getY() || entity.zOld != entity.getZ()
                || animated();
    }

    /** Whether the instances move while the entity stands still. */
    protected boolean animated() {
        return false;
    }

    private void claim(boolean wanted) {
        if (wanted == claimed) return;
        claimed = wanted;
        if (wanted) CLAIMED.add(entity);
        else CLAIMED.remove(entity);
    }

    private void appear(float partialTick) {
        shown = true;
        show(true);
        place(partialTick);
    }

    private void place(float partialTick) {
        moved = moves();
        // as the game does: before its first tick a frame's old position is its block's corner
        float passed = entity.tickCount == 0 ? 1 : partialTick;
        Vector3d at = new Vector3d(Mth.lerp(passed, entity.xOld, entity.getX()),
                Mth.lerp(passed, entity.yOld, entity.getY()), Mth.lerp(passed, entity.zOld, entity.getZ()));
        Vec3i origin = renderOrigin();
        place.translation((float) (at.x - origin.getX()), (float) (at.y - origin.getY()),
                (float) (at.z - origin.getZ()));
        if (SHIPS) ShipPlace.of(entity, at, origin, partialTick, place);
        place(place, partialTick);
    }

    private boolean plain() {
        Minecraft game = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = game.getEntityRenderDispatcher();
        return !game.shouldEntityAppearGlowing(entity) && !entity.displayFireAnimation()
                && !dispatcher.shouldRenderHitBoxes() && !named(dispatcher.crosshairPickEntity == entity);
    }

    private boolean inRange(Vec3 camera) {
        return entity.shouldRender(camera.x, camera.y, camera.z);
    }

    @Override
    protected void _delete() {
        CLAIMED.remove(entity);
    }
}
