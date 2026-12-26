// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.shaderpack.ConformanceReport;
import net.chimera.shaderpack.PackWorkers;
import net.vulkanmod.vulkan.device.DeviceManager;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The terrain programs that passed {@link DepthFirst}'s checks on this driver, kept on disk, as passing them again at
 * each load takes a weak GPU many seconds. A program or driver that changed is checked anew.
 */
public final class DepthFirstProofs {
    /** Past this many, more than a player's packs have, the oldest go. */
    static final int MOST = 1000;
    private static final Pattern PROOF = Pattern.compile("[0-9a-f]{64}");
    /** The running game's; null in tests and tools. */
    private static volatile DepthFirstProofs game;

    private final Path file;
    private final String driver;
    /** Oldest first; null until read. */
    private Set<String> proofs;

    DepthFirstProofs(Path file, String driver) {
        this.file = file;
        this.driver = driver;
    }

    /** Starts keeping the game's in {@code file}; the device must exist. */
    public static void open(Path file) {
        VkPhysicalDeviceProperties device = DeviceManager.deviceProperties;
        StringBuilder driver = new StringBuilder(ChimeraMod.version()).append(' ').append(device.vendorID())
                .append(' ').append(device.deviceID()).append(' ').append(device.driverVersion()).append(' ');
        // tells drivers apart that share a version
        for (int i = 0; i < device.pipelineCacheUUID().remaining(); i++) {
            driver.append(device.pipelineCacheUUID(i)).append(',');
        }
        game = new DepthFirstProofs(file, driver.toString());
    }

    static boolean known(String program) {
        DepthFirstProofs kept = game;
        return kept != null && kept.holds(program);
    }

    static void add(String program) {
        DepthFirstProofs kept = game;
        if (kept != null) PackWorkers.start(() -> kept.keep(program));
    }

    static void drop(String program) {
        DepthFirstProofs kept = game;
        if (kept != null) PackWorkers.start(() -> kept.forget(program));
    }

    synchronized boolean holds(String program) {
        return proofs().contains(proof(program));
    }

    synchronized void keep(String program) {
        if (!proofs().add(proof(program))) return;
        for (Iterator<String> oldest = proofs.iterator(); proofs.size() > MOST; oldest.remove()) oldest.next();
        write();
    }

    synchronized void forget(String program) {
        if (proofs().remove(proof(program))) write();
    }

    private String proof(String program) {
        return ConformanceReport.sha256((driver + '\n' + program).getBytes(StandardCharsets.UTF_8));
    }

    private Set<String> proofs() {
        if (proofs != null) return proofs;
        proofs = new LinkedHashSet<>();
        try {
            // as bytes, since a damaged file may not be text
            String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            text.lines().filter(line -> PROOF.matcher(line).matches()).forEach(proofs::add);
        } catch (NoSuchFileException first) {
            // nothing has passed yet
        } catch (IOException failure) {
            ChimeraMod.LOGGER.debug("[chimera] depth first: cannot read {}", file, failure);
        }
        return proofs;
    }

    /** Through a temporary sibling, so another launch never reads half of it. */
    private void write() {
        try {
            Files.createDirectories(file.getParent());
            Path temporary = Files.createTempFile(file.getParent(), null, null);
            try {
                Files.write(temporary, proofs);
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException failure) {
            ChimeraMod.LOGGER.debug("[chimera] depth first: cannot write {}", file, failure);
        }
    }
}
