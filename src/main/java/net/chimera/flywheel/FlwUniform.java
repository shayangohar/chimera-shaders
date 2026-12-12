// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// The uniforms are those of Flywheel's internal/uniforms/*.glsl, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import java.util.Locale;

/**
 * The uniforms Flywheel promises its shaders, in the order they sit in Chimera's one std140 block. Flywheel keeps
 * them in five blocks; its frustum planes, culling data and transparency noise serve passes this backend lacks, and
 * its debug mode is a define here ({@link FlywheelSettings}).
 */
enum FlwUniform {
    VIEW("mat4 flw_view"),
    VIEW_INVERSE("mat4 flw_viewInverse"),
    VIEW_PREV("mat4 flw_viewPrev"),
    PROJECTION("mat4 flw_projection"),
    PROJECTION_INVERSE("mat4 flw_projectionInverse"),
    PROJECTION_PREV("mat4 flw_projectionPrev"),
    VIEW_PROJECTION("mat4 flw_viewProjection"),
    VIEW_PROJECTION_INVERSE("mat4 flw_viewProjectionInverse"),
    VIEW_PROJECTION_PREV("mat4 flw_viewProjectionPrev"),
    RENDER_ORIGIN("ivec4 _flw_renderOrigin"),
    CAMERA_POS("vec4 _flw_cameraPos"),
    CAMERA_POS_PREV("vec4 _flw_cameraPosPrev"),
    CAMERA_LOOK("vec4 _flw_cameraLook"),
    CAMERA_LOOK_PREV("vec4 _flw_cameraLookPrev"),
    CAMERA_ROT("vec2 flw_cameraRot"),
    CAMERA_ROT_PREV("vec2 flw_cameraRotPrev"),
    VIEWPORT_SIZE("vec2 flw_viewportSize"),
    ASPECT_RATIO("float flw_aspectRatio"),
    DEFAULT_LINE_WIDTH("float flw_defaultLineWidth"),
    VIEW_DISTANCE("float flw_viewDistance"),
    TICKS("uint flw_ticks"),
    PARTIAL_TICK("float flw_partialTick"),
    RENDER_TICKS("float flw_renderTicks"),
    RENDER_SECONDS("float flw_renderSeconds"),
    SYSTEM_SECONDS("float flw_systemSeconds"),
    SYSTEM_MILLIS("uint flw_systemMillis"),
    CAMERA_IN_FLUID("uint flw_cameraInFluid"),
    CAMERA_IN_BLOCK("uint flw_cameraInBlock"),

    FOG_COLOR("vec4 flw_fogColor"),
    FOG_RANGE("vec2 flw_fogRange"),
    FOG_SHAPE("int flw_fogShape"),

    BRIGHTNESS_OPTION("float flw_brightnessOption"),
    FOV_OPTION("uint flw_fovOption"),
    DISTORTION_OPTION("float flw_distortionOption"),
    GLINT_SPEED_OPTION("float flw_glintSpeedOption"),
    GLINT_STRENGTH_OPTION("float flw_glintStrengthOption"),
    BIOME_BLEND_OPTION("uint flw_biomeBlendOption"),
    SMOOTH_LIGHTING_OPTION("uint flw_smoothLightingOption"),
    VIEW_BOBBING_OPTION("uint flw_viewBobbingOption"),
    HIGH_CONTRAST_OPTION("uint flw_highContrastOption"),
    TEXT_BACKGROUND_OPACITY_OPTION("float flw_textBackgroundOpacityOption"),
    TEXT_BACKGROUND_FOR_CHAT_ONLY_OPTION("uint flw_textBackgroundForChatOnlyOption"),
    DARKNESS_PULSING_OPTION("float flw_darknessPulsingOption"),
    DAMAGE_TILT_OPTION("float flw_damageTiltOption"),
    HIDE_LIGHTNING_FLASHES_OPTION("uint flw_hideLightningFlashesOption"),

    EYE_POS("vec4 _flw_eyePos"),
    TEAM_COLOR("vec4 flw_teamColor"),
    EYE_BRIGHTNESS("vec2 flw_eyeBrightness"),
    HELD_LIGHT("float flw_heldLight"),
    PLAYER_EYE_IN_FLUID("uint flw_playerEyeInFluid"),
    PLAYER_EYE_IN_BLOCK("uint flw_playerEyeInBlock"),
    PLAYER_CROUCHING("uint flw_playerCrouching"),
    PLAYER_SLEEPING("uint flw_playerSleeping"),
    PLAYER_SWIMMING("uint flw_playerSwimming"),
    PLAYER_FALL_FLYING("uint flw_playerFallFlying"),
    SHIFT_KEY_DOWN("uint flw_shiftKeyDown"),
    GAME_MODE("uint flw_gameMode"),

    SKY_COLOR("vec4 flw_skyColor"),
    CLOUD_COLOR("vec4 flw_cloudColor"),
    LIGHT0_DIRECTION("vec4 _flw_light0Direction"),
    LIGHT1_DIRECTION("vec4 _flw_light1Direction"),
    LEVEL_DAY("uint flw_levelDay"),
    TIME_OF_DAY("float flw_timeOfDay"),
    LEVEL_HAS_SKY_LIGHT("uint flw_levelHasSkyLight"),
    SUN_ANGLE("float flw_sunAngle"),
    MOON_BRIGHTNESS("float flw_moonBrightness"),
    MOON_PHASE("uint flw_moonPhase"),
    IS_RAINING("uint flw_isRaining"),
    RAIN_LEVEL("float flw_rainLevel"),
    IS_THUNDERING("uint flw_isThundering"),
    THUNDER_LEVEL("float flw_thunderLevel"),
    SKY_DARKEN("float flw_skyDarken"),
    CONSTANT_AMBIENT_LIGHT("uint flw_constantAmbientLight"),
    DIMENSION("uint flw_dimension");

    /** The block's size, a whole number of vec4s. */
    static final int BYTES;
    /** Flywheel's clocks, flw_ticks to flw_systemMillis. */
    static final int CLOCK_BYTES;
    /** The block, then last frame's clocks and where its embedding matrices start, padded to a vec4. */
    static final int MOTION_BYTES;

    /** Flywheel's names for the three-component reads of a vec4, and its constants for the in-fluid values. */
    private static final String NAMES = """
            #define flw_renderOrigin (_flw_renderOrigin.xyz)
            #define flw_cameraPos (_flw_cameraPos.xyz)
            #define flw_cameraLook (_flw_cameraLook.xyz)
            #define flw_cameraPosPrev (_flw_cameraPosPrev.xyz)
            #define flw_cameraLookPrev (_flw_cameraLookPrev.xyz)
            #define flw_eyePos _flw_eyePos.xyz
            #define flw_light0Direction (_flw_light0Direction.xyz)
            #define flw_light1Direction (_flw_light1Direction.xyz)

            #define FLW_CAMERA_IN_FLUID_WATER 1
            #define FLW_CAMERA_IN_FLUID_LAVA 2
            #define FLW_CAMERA_IN_FLUID_UNKNOWN 0xFFFFFFFFu
            #define FLW_CAMERA_IN_BLOCK_POWDER_SNOW 1
            #define FLW_CAMERA_IN_BLOCK_UNKNOWN 0xFFFFFFFFu
            #define FLW_PLAYER_EYE_IN_FLUID_WATER 1
            #define FLW_PLAYER_EYE_IN_FLUID_LAVA 2
            #define FLW_PLAYER_EYE_IN_FLUID_UNKNOWN 0xFFFFFFFFu
            #define FLW_PLAYER_EYE_IN_BLOCK_POWDER_SNOW 1
            #define FLW_PLAYER_EYE_IN_BLOCK_UNKNOWN 0xFFFFFFFFu
            #define FLW_DIMENSION_OVERWORLD 0
            #define FLW_DIMENSION_NETHER 1
            #define FLW_DIMENSION_END 2
            #define FLW_DIMENSION_UNKNOWN 0xFFFFFFFFu
            """;

    static {
        int at = 0;
        for (FlwUniform uniform : values()) {
            at = (at + uniform.type.alignment - 1) & -uniform.type.alignment;
            uniform.offset = at;
            at += uniform.type.bytes;
        }
        BYTES = (at + 15) & ~15;
        CLOCK_BYTES = SYSTEM_MILLIS.offset + Integer.BYTES - TICKS.offset;
        MOTION_BYTES = BYTES + ((CLOCK_BYTES + Integer.BYTES + 15) & ~15);
    }

    private final String declaration;
    final Type type;
    private int offset;

    /** std140 sizes and alignments of the types the block uses. */
    enum Type {
        MAT4(64, 16), VEC4(16, 16), IVEC4(16, 16), VEC2(8, 8), FLOAT(4, 4), INT(4, 4), UINT(4, 4);

        final int bytes;
        final int alignment;

        Type(int bytes, int alignment) {
            this.bytes = bytes;
            this.alignment = alignment;
        }
    }

    FlwUniform(String declaration) {
        this.declaration = declaration;
        this.type = Type.valueOf(declaration.substring(0, declaration.indexOf(' ')).toUpperCase(Locale.ROOT));
    }

    int offset() {
        return offset;
    }

    /**
     * The block's declaration at {@code binding}, with Flywheel's derived names. Each member states its offset,
     * so the compiler holds the shaders to the offsets values are written at.
     */
    static String glsl(int binding) {
        StringBuilder glsl = new StringBuilder("layout(std140, binding = ").append(binding)
                .append(") uniform _ChimeraFlywheelUniforms {\n");
        for (FlwUniform uniform : values()) {
            glsl.append("    layout(offset = ").append(uniform.offset).append(") ").append(uniform.declaration)
                    .append(";\n");
        }
        return glsl.append("""
                #ifdef _CHIMERA_MOTION
                    layout(offset = %d) uint _chimera_lastTicks;
                    float _chimera_lastPartial;
                    float _chimera_lastRenderTicks;
                    float _chimera_lastRenderSeconds;
                    float _chimera_lastSystemSeconds;
                    uint _chimera_lastSystemMillis;
                    uint _chimera_previousEmbeddings;
                #endif
                """.formatted(BYTES)).append("};\n\n").append(NAMES).toString();
    }
}
