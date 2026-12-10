// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's InstanceStructComponent, InstanceAssemblerComponent, SsboInstanceComponent and
// LayoutInterpreter, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.layout.ArrayElementType;
import dev.engine_room.flywheel.api.layout.ElementType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.IntegerRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.layout.MatrixElementType;
import dev.engine_room.flywheel.api.layout.ScalarElementType;
import dev.engine_room.flywheel.api.layout.ValueRepr;
import dev.engine_room.flywheel.api.layout.VectorElementType;
import java.util.StringJoiner;

/**
 * The GLSL an instance layout turns into: the {@code FlwInstance} struct its shader reads, and the function that
 * fills one from the uints {@link PackedInstancer} packed.
 */
final class InstanceGlsl {
    private InstanceGlsl() {
    }

    static String struct(Layout layout) {
        StringBuilder glsl = new StringBuilder("struct FlwInstance {\n");
        for (Layout.Element element : layout.elements()) {
            glsl.append("    ").append(typeName(element.type())).append(' ').append(element.name()).append(";\n");
        }
        return glsl.append("};\n").toString();
    }

    /** Reads instance {@code index} of the draw, whose first uint is {@code _chimera_draw.z}. */
    static String unpack(Layout layout) {
        int words = (layout.byteSize() + 3) / 4;
        StringBuilder glsl = new StringBuilder("FlwInstance _flw_unpackInstance(uint index) {\n")
                .append("    uint base = uint(_chimera_draw.z) + index * ").append(words).append("u;\n");
        for (int word = 0; word < words; word++) {
            glsl.append("    uint u").append(word).append(" = _chimera_instances[base + ").append(word)
                    .append("u];\n");
        }
        StringJoiner fields = new StringJoiner(",\n        ", "    return FlwInstance(\n        ", "\n    );\n");
        for (Layout.Element element : layout.elements()) fields.add(value(element.type(), element.byteOffset()));
        return glsl.append(fields).append("}\n").toString();
    }

    private static String typeName(ElementType type) {
        if (type instanceof ScalarElementType scalar) return scalarName(scalar.repr());
        if (type instanceof VectorElementType vector) return vectorName(vector.repr()) + vector.size();
        if (type instanceof MatrixElementType matrix) return "mat" + matrix.columns() + "x" + matrix.rows();
        if (type instanceof ArrayElementType array) return typeName(array.innerType()) + "[" + array.length() + "]";
        throw new IllegalArgumentException("Unknown instance element type " + type);
    }

    private static String scalarName(ValueRepr repr) {
        if (repr instanceof FloatRepr) return "float";
        return repr instanceof IntegerRepr ? "int" : "uint";
    }

    private static String vectorName(ValueRepr repr) {
        if (repr instanceof FloatRepr) return "vec";
        return repr instanceof IntegerRepr ? "ivec" : "uvec";
    }

    /** The expression for the value of {@code type} that starts {@code byteOffset} bytes into the instance. */
    private static String value(ElementType type, int byteOffset) {
        if (type instanceof ScalarElementType scalar) return component(scalar.repr(), byteOffset);
        if (type instanceof VectorElementType vector) {
            return typeName(type) + components(vector.repr(), byteOffset, vector.size());
        }
        if (type instanceof MatrixElementType matrix) {
            // column after column, as the writers store a matrix
            return typeName(type) + components(matrix.repr(), byteOffset, matrix.rows() * matrix.columns());
        }
        if (type instanceof ArrayElementType array) {
            StringJoiner items = new StringJoiner(", ", typeName(type) + "(", ")");
            for (int i = 0; i < array.length(); i++) {
                items.add(value(array.innerType(), byteOffset + i * array.innerType().byteSize()));
            }
            return items.toString();
        }
        throw new IllegalArgumentException("Unknown instance element type " + type);
    }

    private static String components(ValueRepr repr, int byteOffset, int count) {
        StringJoiner components = new StringJoiner(", ", "(", ")");
        for (int i = 0; i < count; i++) components.add(component(repr, byteOffset + i * repr.byteSize()));
        return components.toString();
    }

    /** One number: its bits cut from the uint they are packed in, then read as its representation says. */
    private static String component(ValueRepr repr, int byteOffset) {
        String word = "u" + byteOffset / 4;
        int shift = byteOffset % 4 * 8;
        String bits = switch (repr.byteSize()) {
            case 1 -> "((" + word + " >> " + shift + "u) & 0xFFu)";
            case 2 -> "((" + word + " >> " + shift + "u) & 0xFFFFu)";
            default -> word;
        };
        if (repr instanceof FloatRepr floating) return floating(floating, bits);
        return repr instanceof IntegerRepr ? signed(bits, repr.byteSize()) : bits;
    }

    /** Sign-extends the low bytes of a uint whose other bits are zero. */
    private static String signed(String bits, int bytes) {
        return switch (bytes) {
            case 1 -> "int((" + bits + " ^ 0x80u) - 0x80u)";
            case 2 -> "int((" + bits + " ^ 0x8000u) - 0x8000u)";
            default -> "int(" + bits + ")";
        };
    }

    private static String floating(FloatRepr repr, String bits) {
        String signed = "float(" + signed(bits, repr.byteSize()) + ")";
        String unsigned = "float(" + bits + ")";
        return switch (repr) {
            case FLOAT -> "uintBitsToFloat(" + bits + ")";
            case BYTE, SHORT, INT -> signed;
            case UNSIGNED_BYTE, UNSIGNED_SHORT, UNSIGNED_INT -> unsigned;
            case NORMALIZED_BYTE -> "clamp(" + signed + " / 127.0, -1.0, 1.0)";
            case NORMALIZED_SHORT -> "clamp(" + signed + " / 32767.0, -1.0, 1.0)";
            case NORMALIZED_INT -> "clamp(" + signed + " / 2147483647.0, -1.0, 1.0)";
            case NORMALIZED_UNSIGNED_BYTE -> unsigned + " / 255.0";
            case NORMALIZED_UNSIGNED_SHORT -> unsigned + " / 65535.0";
            case NORMALIZED_UNSIGNED_INT -> unsigned + " / 4294967295.0";
        };
    }
}
