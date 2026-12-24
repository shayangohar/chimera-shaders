// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.InstanceWriter;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.model.IndexSequence;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.vertex.MutableVertexList;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.chimera.shaderpack.PackEntityIdResolver;
import net.minecraft.resources.ResourceLocation;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.lwjgl.system.MemoryUtil;

/** Stand-ins for what a mod hands Flywheel: instances, their type, meshes, models and materials. */
final class Fixtures {
    private Fixtures() {
    }

    /** Block 7 gives off light 3. Each pack chooses its id and may supply an entity map. */
    static final class Ids implements BlockIds {
        Object version = new Object();
        int blockId = 42;
        PackEntityIdResolver entities = PackEntityIdResolver.empty();

        void readEntities(Path shaders, String properties) throws IOException {
            Files.writeString(shaders.resolve("entity.properties"), properties);
            entities = PackEntityIdResolver.parse(shaders, Map.of()).resolver();
        }

        @Override
        public int id(int block) {
            return block == 7 ? blockId : -1;
        }

        @Override
        public int emission(int block) {
            return 3;
        }

        @Override
        public Object version() {
            return version;
        }
    }

    /** An instance that packs to one int. */
    static final class Dot implements Instance {
        final DotType type;
        final InstanceHandle handle;
        int value;

        Dot(DotType type, InstanceHandle handle) {
            this.type = type;
            this.handle = handle;
        }

        @Override
        public InstanceType<?> type() {
            return type;
        }

        @Override
        public InstanceHandle handle() {
            return handle;
        }
    }

    /** Dots whose layout takes {@code bytes}; the value is written first. */
    record DotType(int bytes) implements InstanceType<Dot> {
        @Override
        public Dot create(InstanceHandle handle) {
            return new Dot(this, handle);
        }

        @Override
        public Layout layout() {
            return new Layout() {
                @Override
                public List<Element> elements() {
                    return List.of();
                }

                @Override
                public Map<String, Element> asMap() {
                    return Map.of();
                }

                @Override
                public int byteSize() {
                    return bytes;
                }

                @Override
                public int byteAlignment() {
                    return 1;
                }
            };
        }

        @Override
        public InstanceWriter<Dot> writer() {
            return (address, dot) -> MemoryUtil.memPutInt(address, dot.value);
        }

        @Override
        public ResourceLocation vertexShader() {
            return ResourceLocation.fromNamespaceAndPath("chimera", "instance/dot.vert");
        }

        @Override
        public ResourceLocation cullShader() {
            return ResourceLocation.fromNamespaceAndPath("chimera", "instance/cull/dot.glsl");
        }
    }

    /** Dots of any layout, drawn by the shader at {@code vertexShader}; {@code writer} packs one. */
    record ShapedType(Layout layout, ResourceLocation vertexShader, InstanceWriter<Dot> writer)
            implements InstanceType<Dot> {
        @Override
        public Dot create(InstanceHandle handle) {
            return new Dot(null, handle);
        }

        @Override
        public ResourceLocation cullShader() {
            return vertexShader;
        }
    }

    /** Index {@code i} is {@code i}. */
    static final IndexSequence COUNTING = (address, count) -> {
        for (int i = 0; i < count; i++) MemoryUtil.memPutInt(address + i * 4L, i);
    };

    /** A mesh whose vertex {@code i} sits at x = {@code tag + i}. */
    static Mesh mesh(int tag, int vertices, int indices, IndexSequence sequence) {
        return new Mesh() {
            @Override
            public int vertexCount() {
                return vertices;
            }

            @Override
            public void write(MutableVertexList list) {
                for (int i = 0; i < vertices; i++) list.x(i, tag + i);
            }

            @Override
            public IndexSequence indexSequence() {
                return sequence;
            }

            @Override
            public int indexCount() {
                return indices;
            }

            @Override
            public Vector4fc boundingSphere() {
                return new Vector4f(0, 0, 0, 1);
            }
        };
    }

    /** A level with no light and no blocks. */
    static final LightSections.Source DARK = (x, y, z) -> 0;

    /** {@code level} with a ship as {@code scene}, its light counted from section {@code plot} on x and z. */
    static LightSections.Source withShip(LightSections.Source level, int scene, int plot) {
        return new LightSections.Source() {
            @Override
            public int at(int x, int y, int z) {
                return level.at(x, y, z);
            }

            @Override
            public LightSections.Scene scene(int x, int z) {
                return x > plot / 2 ? new LightSections.Scene(scene, plot, plot) : null;
            }
        };
    }

    static Mesh mesh(int tag, int vertices) {
        return mesh(tag, vertices, vertices, COUNTING);
    }

    static Model model(Model.ConfiguredMesh... meshes) {
        List<Model.ConfiguredMesh> list = List.of(meshes);
        return new Model() {
            @Override
            public List<ConfiguredMesh> meshes() {
                return list;
            }

            @Override
            public Vector4fc boundingSphere() {
                return new Vector4f(0, 0, 0, 1);
            }
        };
    }

    /** A model of one mesh in Flywheel's default material. */
    static Model model(Mesh mesh) {
        return model(new Model.ConfiguredMesh(material(), mesh));
    }

    static Material material() {
        return SimpleMaterial.builder().build();
    }

    static <I extends Instance> InstancerKey<I> key(InstanceType<I> type, Model model, int bias) {
        return new InstancerKey<>(null, VisualOwner.NONE, type, model, bias);
    }
}
