// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Flywheel's settings that shape a program: {@code /flywheel lightSmoothness} and {@code /flywheel debug shader}. Both
 * live outside its API, so they are read through reflection, with Flywheel's defaults where that fails.
 *
 * @param lightSmoothness     {@code _FLW_LIGHT_SMOOTHNESS}, as Flywheel's {@code LightSmoothness} defines it
 * @param innerFaceCorrection whether {@code _FLW_INNER_FACE_CORRECTION} is defined
 * @param debugMode           the ordinal of Flywheel's {@code DebugMode}; 0 is off
 */
record FlywheelSettings(int lightSmoothness, boolean innerFaceCorrection, int debugMode) {
    /** Light smoothed as chunk meshing smooths it. */
    static final int SMOOTH = 2;
    static final FlywheelSettings DEFAULT = new FlywheelSettings(SMOOTH, false, 0);

    /** The settings as Flywheel's config and commands last left them. */
    static FlywheelSettings current() {
        try {
            String light = Handles.LIGHT == null ? "SMOOTH" : ((Enum<?>) Handles.LIGHT.invoke()).name();
            int debug = Handles.DEBUG == null ? 0 : (int) Handles.DEBUG.invoke();
            return of(light, debug);
        } catch (Throwable failure) {
            return DEFAULT;
        }
    }

    /** {@code light} names a {@code LightSmoothness}, read as its {@code onCompile} reads it. */
    static FlywheelSettings of(String light, int debugMode) {
        return switch (light) {
            case "FLAT" -> new FlywheelSettings(0, false, debugMode);
            case "TRI_LINEAR" -> new FlywheelSettings(1, false, debugMode);
            case "SMOOTH_INNER_FACE_CORRECTED" -> new FlywheelSettings(SMOOTH, true, debugMode);
            default -> new FlywheelSettings(SMOOTH, false, debugMode);
        };
    }

    /** Looked up on first use, so a test without Flywheel's backend never reaches for it. */
    private static final class Handles {
        private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
        static final MethodHandle LIGHT = find(Handles::lightSmoothness);
        static final MethodHandle DEBUG = find(Handles::debugMode);

        private interface Finder {
            MethodHandle find() throws ReflectiveOperationException;
        }

        private static MethodHandle find(Finder finder) {
            try {
                return finder.find();
            } catch (ReflectiveOperationException | RuntimeException failure) {
                LOGGER.warn("[chimera] flywheel: cannot read a setting of Flywheel's ({}); its default stands",
                        failure.toString());
                return null;
            }
        }

        private static MethodHandle lightSmoothness() throws ReflectiveOperationException {
            Class<?> config = Class.forName("dev.engine_room.flywheel.backend.BackendConfig");
            Class<?> smoothness = Class.forName("dev.engine_room.flywheel.backend.compile.LightSmoothness");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            return MethodHandles.filterReturnValue(lookup.findStaticGetter(config, "INSTANCE", config),
                    lookup.findVirtual(config, "lightSmoothness", MethodType.methodType(smoothness)));
        }

        private static MethodHandle debugMode() throws ReflectiveOperationException {
            Class<?> uniforms = Class.forName("dev.engine_room.flywheel.backend.engine.uniform.FrameUniforms");
            // private; Flywheel's debug command sets it
            return MethodHandles.privateLookupIn(uniforms, MethodHandles.lookup())
                    .findStaticGetter(uniforms, "debugMode", int.class);
        }
    }
}
