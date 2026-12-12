// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.chimera.shaderpack.PackEntityIdResolver;

/** Resolves visuals' owners to the pack's ids, once each, and sees when new ids leave made visuals wrong. */
final class VisualOwners {
    private final BlockIds blocks;
    private final Supplier<PackEntityIdResolver> entities;
    // Flywheel's workers make visuals
    private final Map<String, VisualOwner> byEntity = new ConcurrentHashMap<>();
    private final Map<Integer, VisualOwner> byBlock = new ConcurrentHashMap<>();
    private Object blocksSeen;
    private PackEntityIdResolver entitiesSeen;

    VisualOwners(BlockIds blocks, Supplier<PackEntityIdResolver> entities) {
        this.blocks = blocks;
        this.entities = entities;
        blocksSeen = blocks.version();
        entitiesSeen = entities.get();
    }

    /** An entity type's, by registry name. */
    VisualOwner entity(String name) {
        return byEntity.computeIfAbsent(name, this::resolveEntity);
    }

    /** A block entity's, by the game's number for its block state. */
    VisualOwner blockEntity(int block) {
        return byBlock.computeIfAbsent(block, this::resolveBlock);
    }

    /**
     * Render thread, each frame: whether either map changed an id some visual was made with. Those owners resolve
     * afresh from here on, and the visuals made with them must be made again.
     */
    boolean changed() {
        Object blockIds = blocks.version();
        PackEntityIdResolver entityIds = entities.get();
        if (blockIds == blocksSeen && entityIds == entitiesSeen) return false;
        blocksSeen = blockIds;
        entitiesSeen = entityIds;
        return byEntity.entrySet().removeIf(owner -> !owner.getValue().equals(resolveEntity(owner.getKey())))
                | byBlock.entrySet().removeIf(owner -> !owner.getValue().equals(resolveBlock(owner.getKey())));
    }

    private VisualOwner resolveEntity(String name) {
        return new VisualOwner(true, entities.get().resolveName(name) & 0xFFFF);
    }

    private VisualOwner resolveBlock(int block) {
        return new VisualOwner(false, blocks.id(block) & 0xFFFF);
    }
}
