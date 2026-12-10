// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.IntegerRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.layout.UnsignedIntegerRepr;
import org.junit.jupiter.api.Test;

/** An instance layout becomes a struct and the code that reads one from packed uints. */
final class InstanceGlslTest {
    @Test
    void theStructNamesEachElementByItsGlslType() {
        Layout layout = new Layouts()
                .matrix("pose", FloatRepr.FLOAT, 4)
                .element("normal", new Layouts.Matrix(FloatRepr.FLOAT, 3, 2))
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .vector("mask", UnsignedIntegerRepr.UNSIGNED_BYTE, 3)
                .scalar("speed", FloatRepr.FLOAT)
                .scalar("count", IntegerRepr.INT)
                .scalar("flags", UnsignedIntegerRepr.UNSIGNED_SHORT)
                .element("weights", new Layouts.Array(new Layouts.Vector(FloatRepr.FLOAT, 2), 3))
                .build();
        assertEquals("""
                struct FlwInstance {
                    mat4x4 pose;
                    mat2x3 normal;
                    vec4 color;
                    ivec2 overlay;
                    uvec3 mask;
                    float speed;
                    int count;
                    uint flags;
                    vec2[3] weights;
                };
                """, InstanceGlsl.struct(layout));
    }

    @Test
    void everyNumberIsCutFromItsUintAndReadAsItsKind() {
        Layout layout = new Layouts()
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .scalar("speed", FloatRepr.FLOAT)
                .vector("axis", FloatRepr.NORMALIZED_BYTE, 3)
                .scalar("id", UnsignedIntegerRepr.UNSIGNED_BYTE)
                .scalar("step", IntegerRepr.BYTE)
                .scalar("turn", FloatRepr.NORMALIZED_SHORT)
                .scalar("seed", IntegerRepr.INT)
                .build();
        assertEquals(28, layout.byteSize());
        assertEquals("""
                FlwInstance _flw_unpackInstance(uint index) {
                    uint base = uint(_chimera_draw.z) + index * 7u;
                    uint u0 = _chimera_instances[base + 0u];
                    uint u1 = _chimera_instances[base + 1u];
                    uint u2 = _chimera_instances[base + 2u];
                    uint u3 = _chimera_instances[base + 3u];
                    uint u4 = _chimera_instances[base + 4u];
                    uint u5 = _chimera_instances[base + 5u];
                    uint u6 = _chimera_instances[base + 6u];
                    return FlwInstance(
                        vec4(float(((u0 >> 0u) & 0xFFu)) / 255.0, float(((u0 >> 8u) & 0xFFu)) / 255.0, \
                float(((u0 >> 16u) & 0xFFu)) / 255.0, float(((u0 >> 24u) & 0xFFu)) / 255.0),
                        ivec2(int((((u1 >> 0u) & 0xFFFFu) ^ 0x8000u) - 0x8000u), \
                int((((u1 >> 16u) & 0xFFFFu) ^ 0x8000u) - 0x8000u)),
                        vec2(float(((u2 >> 0u) & 0xFFFFu)), float(((u2 >> 16u) & 0xFFFFu))),
                        uintBitsToFloat(u3),
                        vec3(clamp(float(int((((u4 >> 0u) & 0xFFu) ^ 0x80u) - 0x80u)) / 127.0, -1.0, 1.0), \
                clamp(float(int((((u4 >> 8u) & 0xFFu) ^ 0x80u) - 0x80u)) / 127.0, -1.0, 1.0), \
                clamp(float(int((((u4 >> 16u) & 0xFFu) ^ 0x80u) - 0x80u)) / 127.0, -1.0, 1.0)),
                        ((u4 >> 24u) & 0xFFu),
                        int((((u5 >> 0u) & 0xFFu) ^ 0x80u) - 0x80u),
                        clamp(float(int((((u5 >> 16u) & 0xFFFFu) ^ 0x8000u) - 0x8000u)) / 32767.0, -1.0, 1.0),
                        int(u6)
                    );
                }
                """, InstanceGlsl.unpack(layout));
    }

    @Test
    void theRarerKindsAndArraysReadTheSameWay() {
        Layout layout = Layouts.everyKind().build();
        assertEquals(48, layout.byteSize());
        String unpack = InstanceGlsl.unpack(layout);
        assertTrue(unpack.contains("""
                    return FlwInstance(
                        float(int((((u0 >> 0u) & 0xFFu) ^ 0x80u) - 0x80u)),
                        float(((u0 >> 8u) & 0xFFu)),
                        float(int((((u0 >> 16u) & 0xFFFFu) ^ 0x8000u) - 0x8000u)),
                        float(((u1 >> 0u) & 0xFFFFu)) / 65535.0,
                        float(int(u2)),
                        float(u3),
                        clamp(float(int(u4)) / 2147483647.0, -1.0, 1.0),
                        float(u5) / 4294967295.0,
                        u6,
                        ((u7 >> 0u) & 0xFFFFu),
                        vec2[2](vec2(uintBitsToFloat(u8), uintBitsToFloat(u9)), \
                vec2(uintBitsToFloat(u10), uintBitsToFloat(u11)))
                    );
                """), unpack);
    }

    @Test
    void aLayoutOfBytesStillTakesAWholeUint() {
        Layout layout = new Layouts().vector("axis", UnsignedIntegerRepr.UNSIGNED_BYTE, 3).build();
        assertEquals(3, layout.byteSize());
        assertEquals("""
                FlwInstance _flw_unpackInstance(uint index) {
                    uint base = uint(_chimera_draw.z) + index * 1u;
                    uint u0 = _chimera_instances[base + 0u];
                    return FlwInstance(
                        uvec3(((u0 >> 0u) & 0xFFu), ((u0 >> 8u) & 0xFFu), ((u0 >> 16u) & 0xFFu))
                    );
                }
                """, InstanceGlsl.unpack(layout));
    }

    @Test
    void aMatrixIsReadColumnAfterColumn() {
        Layout layout = new Layouts()
                .element("turn", new Layouts.Matrix(FloatRepr.FLOAT, 2, 2))
                .scalar("tint", FloatRepr.NORMALIZED_UNSIGNED_BYTE)
                .build();
        assertEquals("""
                FlwInstance _flw_unpackInstance(uint index) {
                    uint base = uint(_chimera_draw.z) + index * 5u;
                    uint u0 = _chimera_instances[base + 0u];
                    uint u1 = _chimera_instances[base + 1u];
                    uint u2 = _chimera_instances[base + 2u];
                    uint u3 = _chimera_instances[base + 3u];
                    uint u4 = _chimera_instances[base + 4u];
                    return FlwInstance(
                        mat2x2(uintBitsToFloat(u0), uintBitsToFloat(u1), uintBitsToFloat(u2), uintBitsToFloat(u3)),
                        float(((u4 >> 0u) & 0xFFu)) / 255.0
                    );
                }
                """, InstanceGlsl.unpack(layout));
    }
}
