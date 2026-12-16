// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.PackDevice;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A module compiled in one launch is read in the next unless anything that decides it changed, and a damaged or
 * unwritable cache only costs the compile.
 */
final class ShaderDiskCacheTest {
    private static final long ROOMY = 1L << 20;
    /** A module of {@link #module} and its header. */
    private static final int FILE = 24;

    @TempDir
    private Path root;
    private final AtomicInteger compiles = new AtomicInteger();

    @Test
    void theNextLaunchReadsWhatThisOneCompiled() {
        byte[] first = compile(launch(ROOMY), "optimised", "void main() {}", 1);
        ShaderDiskCache next = launch(ROOMY);
        assertArrayEquals(first, compile(next, "optimised", "void main() {}", 2));
        assertEquals(1, compiles.get(), "the next launch compiled it again");
        assertEquals("disk cache: 1 read, 0 written", next.report());
        assertEquals("disk cache: 0 read, 0 written", next.report(), "each load counts its own");
    }

    @Test
    void anyOtherInputIsAnotherModule() {
        compile(launch(ROOMY), "optimised", "void main() {}", 1);
        compile(launch(ROOMY), "optimised", "void main() { }", 2);
        compile(launch(ROOMY), "plain", "void main() {}", 3);
        compile(new ShaderDiskCache(root, () -> ROOMY, () -> "another shaderc"), "optimised", "void main() {}", 4);
        assertEquals(4, compiles.get());
    }

    @Test
    void aDamagedFileIsCompiledAndReplaced() throws IOException {
        byte[] module = compile(launch(ROOMY), "", "a", 1);
        Path file = files().get(0);
        byte[] whole = Files.readAllBytes(file);
        byte[] flipped = whole.clone();
        flipped[FILE - 2] ^= 1;
        byte[] otherLayout = whole.clone();
        otherLayout[0]++;
        int compiled = 1;
        for (byte[] damaged : List.of(flipped, otherLayout, new byte[0], new byte[FILE],
                Arrays.copyOf(whole, FILE - 4))) {
            Files.write(file, damaged);
            assertArrayEquals(module, compile(launch(ROOMY), "", "a", 1));
            assertEquals(++compiled, compiles.get(), "a damaged module was used");
            assertArrayEquals(whole, Files.readAllBytes(file));
        }
    }

    @Test
    void aFolderThatCannotBeWrittenOnlyCostsTheCompile() throws IOException {
        Path blocked = Files.writeString(root.resolve("blocked"), "not a folder");
        ShaderDiskCache cache = new ShaderDiskCache(blocked, () -> ROOMY, () -> "shaderc");
        compile(cache, "", "a", 1);
        compile(cache, "", "a", 1);
        cache.trim();
        cache.clear();
        assertEquals(2, compiles.get());
        assertEquals("not a folder", Files.readString(blocked));
    }

    /** A read-only folder refuses the new time, which is no reason to compile the module again. */
    @Test
    void aModuleWhoseLastUseCannotBeRenewedIsStillRead() throws IOException {
        compile(launch(ROOMY), "", "a", 1);
        Path file = files().get(0);
        age(file, Duration.ofHours(2));
        AclFileAttributeView access = Files.getFileAttributeView(file, AclFileAttributeView.class);
        Assumptions.assumeTrue(access != null, "no access control list to refuse the new time with");
        List<AclEntry> before = access.getAcl();
        List<AclEntry> refused = new ArrayList<>(before);
        refused.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(access.getOwner())
                .setPermissions(AclEntryPermission.WRITE_ATTRIBUTES).build());
        access.setAcl(refused);
        try {
            assertThrows(IOException.class, () -> age(file, Duration.ZERO), "the test's refusal did not take");
            compile(launch(ROOMY), "", "a", 1);
            assertEquals(1, compiles.get());
        } finally {
            access.setAcl(before);
        }
    }

    /** Two threads can want one stage at once, and Windows lets only one of them put the file in place. */
    @Test
    void threadsCompilingOneModuleAtOnceAllKeepIt() throws IOException {
        ShaderDiskCache cache = launch(ROOMY);
        for (int round = 0; round < 50; round++) {
            String text = "text " + round;
            IntStream.range(0, 8).parallel()
                    .forEach(thread -> assertArrayEquals(module(1), compile(cache, "", text, 1)));
        }
        assertEquals(50, files().size(), "a module or a temporary file was left over");
        assertFalse(cache.warned(), "a race between writers of one module was reported as a failure");
    }

    @Test
    void keepsNothingWhileOffOrWithoutAKnownCompiler() throws IOException {
        compile(launch(0L), "", "a", 1);
        compile(new ShaderDiskCache(root, () -> ROOMY, () -> ""), "", "a", 1);
        assertEquals(List.of(), files());

        compile(launch(ROOMY), "", "a", 1);
        ShaderDiskCache off = launch(0L);
        compile(off, "", "a", 1);
        assertEquals(4, compiles.get(), "off still read the cache");
        off.trim();
        assertEquals(1, files().size(), "turning the cache off threw away what it kept");
        assertEquals(FILE, off.bytes());
    }

    @Test
    void theLeastRecentlyUsedGoPastTheLimit() throws IOException {
        ShaderDiskCache cache = launch(ROOMY);
        for (String text : List.of("a", "b", "c")) {
            List<Path> before = files();
            compile(cache, "", text, 1);
            // a was written first, c last, all hours ago
            Path added = files().stream().filter(file -> !before.contains(file)).findFirst().orElseThrow();
            age(added, Duration.ofHours(30 - before.size()));
        }
        compile(cache, "", "a", 1);
        assertEquals(3, compiles.get());

        AtomicLong limit = new AtomicLong(2 * FILE);
        ShaderDiskCache smaller = new ShaderDiskCache(root, limit::get, () -> "shaderc");
        smaller.trim();
        assertEquals(2 * FILE, smaller.bytes());
        compile(smaller, "", "a", 1);
        compile(smaller, "", "c", 1);
        assertEquals(3, compiles.get(), "reading a module did not renew it");
        compile(smaller, "", "b", 1);
        assertEquals(4, compiles.get(), "the least recently used module was kept past the limit");

        limit.set(1);
        smaller.trim();
        assertEquals(List.of(), files(), "a lower limit applies to what is there");
        assertEquals(0L, smaller.bytes());
    }

    @Test
    void clearingLeavesOtherFilesAlone() throws IOException {
        ShaderDiskCache cache = launch(ROOMY);
        compile(cache, "", "a", 1);
        Path notes = Files.writeString(root.resolve("notes.txt"), "mine");
        cache.clear();
        assertEquals(List.of(notes), files());
        assertEquals(0L, cache.bytes());
        compile(cache, "", "a", 1);
        assertEquals(2, compiles.get());
    }

    @Test
    void trimmingRemovesWhatACrashLeft() throws IOException {
        Path old = Files.writeString(root.resolve("123.tmp"), "half a module");
        age(old, Duration.ofHours(2));
        Path writing = Files.writeString(root.resolve("456.tmp"), "another launch is writing this");
        launch(ROOMY).trim();
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(writing));
    }

    /** Through shaderc and the game's entry point, as a pack's stages compile. */
    @Test
    void theCompilerReadsItsOwnModulesBack() throws IOException {
        String source = """
                #version 450
                layout(location = 0) in float depth;
                layout(location = 0) out vec4 color;
                void main() { color = vec4(float(double(depth) * 3.0lf)); }
                """;
        ShaderDiskCache.open(root, () -> ROOMY);
        byte[] compiled = shader(source, GlslCompiler.Settings.OPTIMIZED);
        assertEquals(1, files().size());
        ShaderDiskCache.open(root, () -> ROOMY);
        assertArrayEquals(compiled, shader(source, GlslCompiler.Settings.OPTIMIZED));
        assertEquals(1, files().size());
        shader(source, GlslCompiler.Settings.PLAIN);
        assertEquals(2, files().size(), "another request is another module");
        assertEquals("disk cache: 1 read, 1 written", ShaderDiskCache.endLoad());

        // a module kept on one GPU is still refused on a GPU that cannot run it
        PackDevice before = PackDevice.current();
        try {
            PackDevice.set(PackDevice.offline("intel"));
            assertThrows(IllegalStateException.class, () -> shader(source, GlslCompiler.Settings.OPTIMIZED));
        } finally {
            PackDevice.set(before);
        }
    }

    @Test
    void everythingAskedOfTheCompilerIsPartOfTheName() throws IOException {
        String source = "#version 450\nvoid main() {}\n";
        ShaderDiskCache.open(root, () -> ROOMY);
        List<GlslCompiler.Settings> settings = List.of(GlslCompiler.Settings.PLAIN, GlslCompiler.Settings.OPTIMIZED,
                new GlslCompiler.Settings(false, true, List.of()),
                new GlslCompiler.Settings(false, false, List.of(1024, 1024, 64)),
                new GlslCompiler.Settings(false, false, List.of(1024, 1024, 1024)));
        settings.forEach(asked -> shader(source, asked));
        assertEquals(settings.size(), files().size());
        shader(source, Shaderc.shaderc_glsl_vertex_shader, GlslCompiler.Settings.PLAIN);
        assertEquals(settings.size() + 1, files().size(), "a vertex stage read the fragment stage of the same text");
    }

    /** The trim runs in the background once a load has written. */
    @Test
    void aLoadThatWroteIsTrimmed() throws Exception {
        ShaderDiskCache.open(root, () -> 1L);
        shader("#version 450\nvoid main() {}\n", GlslCompiler.Settings.PLAIN);
        assertEquals(1, files().size());
        ShaderDiskCache.endLoad();
        for (int wait = 0; wait < 500 && !files().isEmpty(); wait++) Thread.sleep(10);
        assertEquals(List.of(), files());
    }

    private static byte[] shader(String source, GlslCompiler.Settings settings) {
        return shader(source, Shaderc.shaderc_glsl_fragment_shader, settings);
    }

    private static byte[] shader(String source, int kind, GlslCompiler.Settings settings) {
        ByteBuffer module = GlslCompiler.compile("test", source, kind, settings);
        byte[] bytes = new byte[module.remaining()];
        module.duplicate().get(bytes);
        MemoryUtil.memFree(module);
        return bytes;
    }

    private ShaderDiskCache launch(long limit) {
        return new ShaderDiskCache(root, () -> limit, () -> "shaderc");
    }

    private byte[] compile(ShaderDiskCache cache, String how, String text, int marker) {
        return cache.moduleOf(how, text, () -> {
            compiles.incrementAndGet();
            return module(marker);
        });
    }

    /** Four words, the first SPIR-V's magic. */
    private static byte[] module(int marker) {
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(0x07230203).putInt(marker).array();
    }

    private List<Path> files() throws IOException {
        try (Stream<Path> files = Files.list(root)) {
            return files.sorted().toList();
        }
    }

    private static void age(Path file, Duration age) throws IOException {
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(age)));
    }
}
