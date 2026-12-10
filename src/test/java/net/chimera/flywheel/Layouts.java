// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.layout.ArrayElementType;
import dev.engine_room.flywheel.api.layout.ElementType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.layout.MatrixElementType;
import dev.engine_room.flywheel.api.layout.ScalarElementType;
import dev.engine_room.flywheel.api.layout.UnsignedIntegerRepr;
import dev.engine_room.flywheel.api.layout.ValueRepr;
import dev.engine_room.flywheel.api.layout.VectorElementType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Instance layouts built by Flywheel's rules, without Flywheel's own builder, which needs the whole mod: an
 * element starts at the next multiple of its number size, and the layout ends on a multiple of the largest.
 */
final class Layouts {
    private final List<Layout.Element> elements = new ArrayList<>();
    private int end;
    private int alignment = 1;

    record Scalar(ValueRepr repr) implements ScalarElementType {
        @Override
        public int byteSize() {
            return repr.byteSize();
        }

        @Override
        public int byteAlignment() {
            return repr.byteSize();
        }
    }

    record Vector(ValueRepr repr, int size) implements VectorElementType {
        @Override
        public int byteSize() {
            return repr.byteSize() * size;
        }

        @Override
        public int byteAlignment() {
            return repr.byteSize();
        }
    }

    record Matrix(FloatRepr repr, int rows, int columns) implements MatrixElementType {
        @Override
        public int byteSize() {
            return repr.byteSize() * rows * columns;
        }

        @Override
        public int byteAlignment() {
            return repr.byteSize();
        }
    }

    record Array(ElementType innerType, int length) implements ArrayElementType {
        @Override
        public int byteSize() {
            return innerType.byteSize() * length;
        }

        @Override
        public int byteAlignment() {
            return innerType.byteAlignment();
        }
    }

    private record Element(String name, ElementType type, int byteOffset) implements Layout.Element {
        @Override
        public int paddedByteSize() {
            return type.byteSize();
        }

        @Override
        public int paddingByteSize() {
            return 0;
        }
    }

    /** One element of each kind the first few layouts in the tests leave out, read by {@link #EVERY_KIND_SUM}. */
    static Layouts everyKind() {
        return new Layouts().scalar("a", FloatRepr.BYTE).scalar("b", FloatRepr.UNSIGNED_BYTE)
                .scalar("c", FloatRepr.SHORT).scalar("d", FloatRepr.NORMALIZED_UNSIGNED_SHORT)
                .scalar("e", FloatRepr.INT).scalar("f", FloatRepr.UNSIGNED_INT)
                .scalar("g", FloatRepr.NORMALIZED_INT).scalar("h", FloatRepr.NORMALIZED_UNSIGNED_INT)
                .scalar("i", UnsignedIntegerRepr.UNSIGNED_INT).scalar("j", UnsignedIntegerRepr.UNSIGNED_SHORT)
                .element("k", new Array(new Vector(FloatRepr.FLOAT, 2), 2));
    }

    /** A GLSL expression over an instance {@code i} of {@link #everyKind}. */
    static final String EVERY_KIND_SUM = "i.a + i.b + i.c + i.d + i.e + i.f + i.g + i.h + float(i.i + i.j) + i.k[1].y";

    Layouts scalar(String name, ValueRepr repr) {
        return element(name, new Scalar(repr));
    }

    Layouts vector(String name, ValueRepr repr, int size) {
        return element(name, new Vector(repr, size));
    }

    /** A square matrix, as Flywheel's two-argument builder method makes. */
    Layouts matrix(String name, FloatRepr repr, int size) {
        return element(name, new Matrix(repr, size, size));
    }

    Layouts element(String name, ElementType type) {
        int start = aligned(end, type.byteAlignment());
        elements.add(new Element(name, type, start));
        end = start + type.byteSize();
        alignment = Math.max(alignment, type.byteAlignment());
        return this;
    }

    Layout build() {
        List<Layout.Element> list = List.copyOf(elements);
        Map<String, Layout.Element> byName = new LinkedHashMap<>();
        for (Layout.Element element : list) byName.put(element.name(), element);
        int size = aligned(end, alignment);
        int align = alignment;
        return new Layout() {
            @Override
            public List<Element> elements() {
                return list;
            }

            @Override
            public Map<String, Element> asMap() {
                return byName;
            }

            @Override
            public int byteSize() {
                return size;
            }

            @Override
            public int byteAlignment() {
                return align;
            }
        };
    }

    private static int aligned(int at, int alignment) {
        return (at + alignment - 1) / alignment * alignment;
    }
}
