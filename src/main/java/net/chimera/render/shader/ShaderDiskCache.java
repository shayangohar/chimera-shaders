// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.google.common.base.Suppliers;
import net.chimera.shaderpack.ConformanceReport;
import org.lwjgl.util.shaderc.Shaderc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;

/**
 * SPIR-V kept on disk between launches, one module a file. The file's name hashes all that decides the module: the
 * text shaderc reads, what it is asked for and shaderc itself, so a module is never stale. Past the player's limit
 * the least recently used go.
 */
public final class ShaderDiskCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Changes with the file's layout. */
    private static final int MAGIC = 0x43535631;
    private static final int SPIRV_MAGIC = 0x07230203;
    /** {@link #MAGIC}, then the module's CRC-32C. */
    private static final int HEADER = 8;
    private static final Pattern MODULE = Pattern.compile("[0-9a-f]{64}\\.bin");
    private static final Pattern TEMPORARY = Pattern.compile("\\d+\\.tmp");
    /** A read renews a module's last use once it is this old, and a temporary file this old was left by a crash. */
    private static final long HOUR = 3_600_000L;

    /** The running game's; null in tests and tools, where every module compiles. */
    private static volatile ShaderDiskCache game;

    private final Path folder;
    private final LongSupplier limit;
    private final Supplier<String> compiler;
    private final Set<Path> writing = ConcurrentHashMap.newKeySet();
    private final AtomicInteger read = new AtomicInteger();
    private final AtomicInteger written = new AtomicInteger();
    private final AtomicLong bytes = new AtomicLong();
    private final AtomicBoolean warned = new AtomicBoolean();
    private volatile boolean counted;

    private record Entry(Path file, long size, long used) {}

    /**
     * @param limit the bytes to keep, 0 for no cache; read at each use
     * @param compiler names the compiler; empty when it is unknown, and then nothing is kept
     */
    ShaderDiskCache(Path folder, LongSupplier limit, Supplier<String> compiler) {
        this.folder = folder;
        this.limit = limit;
        this.compiler = Suppliers.memoize(compiler::get);
    }

    /** Starts keeping the game's modules in {@code folder}. */
    public static void open(Path folder, LongSupplier limit) {
        game = new ShaderDiskCache(folder, limit, ShaderDiskCache::shaderc);
    }

    /** The module {@code text} compiles to, from disk when it is there; {@code how} is all else that decides it. */
    static byte[] module(String how, String text, Supplier<byte[]> compile) {
        ShaderDiskCache cache = game;
        return cache == null ? compile.get() : cache.moduleOf(how, text, compile);
    }

    /** Reports the load's reads and writes and resets them, and trims after a load that wrote. */
    public static String endLoad() {
        ShaderDiskCache cache = game;
        if (cache == null || cache.limit.getAsLong() == 0L) return "disk cache off";
        if (!cache.counted || cache.written.get() > 0) trimInBackground();
        return cache.report();
    }

    /** Applies a changed limit and counts what is kept. */
    public static void trimInBackground() {
        inBackground(ShaderDiskCache::trim);
    }

    public static void clearInBackground() {
        inBackground(ShaderDiskCache::clear);
    }

    /** The bytes on disk when last counted, and those written since. */
    public static long keptBytes() {
        ShaderDiskCache cache = game;
        return cache == null ? 0L : cache.bytes.get();
    }

    private static void inBackground(Consumer<ShaderDiskCache> work) {
        ShaderDiskCache cache = game;
        if (cache == null) return;
        Thread thread = new Thread(() -> work.accept(cache), "chimera-shader-cache");
        thread.setDaemon(true);
        thread.start();
    }

    byte[] moduleOf(String how, String text, Supplier<byte[]> compile) {
        if (limit.getAsLong() == 0L || compiler.get().isEmpty()) return compile.get();
        byte[] key = (compiler.get() + '\n' + how + '\n' + text).getBytes(StandardCharsets.UTF_8);
        Path file = folder.resolve(ConformanceReport.sha256(key) + ".bin");
        byte[] kept = read(file);
        if (kept != null) {
            read.incrementAndGet();
            return kept;
        }
        byte[] module = compile.get();
        keep(file, module);
        return module;
    }

    /** Null when the module is not kept, or its file is damaged. */
    private byte[] read(Path file) {
        try {
            byte[] stored = Files.readAllBytes(file);
            byte[] module = intact(stored);
            if (module == null) {
                LOGGER.warn("[chimera] shader cache: {} is damaged; compiling it again", file.getFileName());
                Files.deleteIfExists(file);
                return null;
            }
            renew(file);
            return module;
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException failure) {
            warnOnce("read", failure);
            return null;
        }
    }

    /** Marks the module used now; one in a read-only folder, or trimmed since, is still good to use. */
    private static void renew(Path file) {
        try {
            long now = System.currentTimeMillis();
            if (now - Files.getLastModifiedTime(file).toMillis() > HOUR) {
                Files.setLastModifiedTime(file, FileTime.fromMillis(now));
            }
        } catch (IOException failure) {
            LOGGER.debug("[chimera] shader cache: cannot renew {}: {}", file.getFileName(), failure.toString());
        }
    }

    private static byte[] intact(byte[] stored) {
        int length = stored.length - HEADER;
        if (length < Integer.BYTES || length % Integer.BYTES != 0) return null;
        ByteBuffer words = ByteBuffer.wrap(stored).order(ByteOrder.LITTLE_ENDIAN);
        if (words.getInt() != MAGIC || words.getInt() != checksum(stored, HEADER)
                || words.getInt() != SPIRV_MAGIC) {
            return null;
        }
        return Arrays.copyOfRange(stored, HEADER, stored.length);
    }

    private static int checksum(byte[] data, int from) {
        CRC32C checksum = new CRC32C();
        checksum.update(data, from, data.length - from);
        return (int) checksum.getValue();
    }

    /**
     * Writes through a temporary sibling, so another launch never reads half a module. Of two threads that compiled
     * one module only the first writes it, since Windows refuses to move two files to one name at once.
     */
    private void keep(Path file, byte[] module) {
        if (!writing.add(file)) return;
        try {
            if (!Files.exists(file)) write(file, module);
        } catch (IOException failure) {
            warnOnce("write", failure);
        } finally {
            writing.remove(file);
        }
    }

    private void write(Path file, byte[] module) throws IOException {
        ByteBuffer stored = ByteBuffer.allocate(HEADER + module.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(MAGIC).putInt(checksum(module, 0)).put(module);
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, null, null);
        try {
            Files.write(temporary, stored.array());
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        written.incrementAndGet();
        bytes.addAndGet(stored.capacity());
    }

    /** Deletes the least recently used modules past the limit, and counts the rest; with no limit set, only counts. */
    synchronized void trim() {
        long most = limit.getAsLong();
        List<Entry> modules = entries(MODULE);
        modules.sort(Comparator.comparingLong(Entry::used).reversed());
        long seen = 0L;
        long kept = 0L;
        for (Entry module : modules) {
            seen += module.size();
            if (most == 0L || seen <= most || !delete(module)) kept += module.size();
        }
        long crashed = System.currentTimeMillis() - HOUR;
        entries(TEMPORARY).stream().filter(file -> file.used() < crashed).forEach(this::delete);
        bytes.set(kept);
        counted = true;
    }

    synchronized void clear() {
        bytes.set(entries(MODULE).stream().filter(module -> !delete(module)).mapToLong(Entry::size).sum());
        LOGGER.info("[chimera] shader cache: cleared");
    }

    private boolean delete(Entry entry) {
        try {
            Files.deleteIfExists(entry.file());
            return true;
        } catch (IOException failure) {
            warnOnce("delete", failure);
            return false;
        }
    }

    /** The folder's files named by {@code name}; a player's own files there are left alone. */
    private List<Entry> entries(Pattern name) {
        List<Entry> found = new ArrayList<>();
        if (!Files.isDirectory(folder)) return found;
        try {
            // the walk does not follow links, and a player may link the folder between instances
            Path real = folder.toRealPath();
            Files.walkFileTree(real, EnumSet.noneOf(FileVisitOption.class), 1, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (attributes.isRegularFile() && name.matcher(file.getFileName().toString()).matches()) {
                        found.add(new Entry(file, attributes.size(), attributes.lastModifiedTime().toMillis()));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException failure) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException failure) {
            warnOnce("list", failure);
        }
        return found;
    }

    long bytes() {
        return bytes.get();
    }

    boolean warned() {
        return warned.get();
    }

    String report() {
        return String.format(Locale.ROOT, "disk cache: %d read, %d written", read.getAndSet(0), written.getAndSet(0));
    }

    private void warnOnce(String action, IOException failure) {
        if (warned.compareAndSet(false, true)) {
            LOGGER.warn("[chimera] shader cache: cannot {} in {}; shaders still compile", action, folder, failure);
        }
    }

    /** Names shaderc by its library's hash, since another build may compile the same text differently. */
    private static String shaderc() {
        String library = Shaderc.getLibrary().getPath();
        if (library == null) {
            LOGGER.debug("[chimera] shader cache: off, shaderc's library has no path");
            return "";
        }
        try {
            return ConformanceReport.sha256(Files.readAllBytes(Path.of(library)));
        } catch (IOException failure) {
            LOGGER.warn("[chimera] shader cache: off, cannot read {}", library, failure);
            return "";
        }
    }
}
