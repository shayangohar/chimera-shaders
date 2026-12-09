// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutByte;
import static org.lwjgl.system.MemoryUtil.memPutInt;
import static org.lwjgl.system.MemoryUtil.memPutShort;
import static org.lwjgl.system.MemoryUtil.memSet;

/**
 * Streamline's struct layouts as MSVC compiles them, read from the file tools/streamline-layout prints, so no
 * offset is copied by hand.
 */
final class SlLayout {
    private static final String FILE = "/assets/chimera/streamline/layout.txt";
    private static final Map<String, String> VALUES = read();
    private static final int TYPE = offset("BaseStructure.structType");
    private static final int VERSION = offset("BaseStructure.structVersion");

    /** A Streamline struct: its size, version and the GUID that names its type. */
    record Struct(String name, int size, int version, byte[] guid) {
        /** Zeroes the struct at {@code address} and writes its header. */
        void init(long address) {
            memSet(address, 0, size);
            // StructType: a little-endian word and two shorts, then eight bytes in order
            memPutInt(address + TYPE, (guid[0] & 0xFF) << 24 | (guid[1] & 0xFF) << 16 | (guid[2] & 0xFF) << 8
                    | guid[3] & 0xFF);
            memPutShort(address + TYPE + 4, (short) ((guid[4] & 0xFF) << 8 | guid[5] & 0xFF));
            memPutShort(address + TYPE + 6, (short) ((guid[6] & 0xFF) << 8 | guid[7] & 0xFF));
            for (int index = 8; index < 16; index++) memPutByte(address + TYPE + index, guid[index]);
            memPutAddress(address + VERSION, version);
        }
    }

    private SlLayout() {}

    static Struct struct(String name) {
        return new Struct(name, number(name + " size"), number(name + " version"),
                HexFormat.of().parseHex(value(name + " guid")));
    }

    /** The offset of {@code field}, named as Struct.field. */
    static int offset(String field) {
        return number(field);
    }

    /** sl::kSDKVersion, which slInit checks the plugins against. */
    static long sdkVersion() {
        return Long.parseLong(value("sdk version"), 16);
    }

    private static int number(String key) {
        return Integer.parseInt(value(key));
    }

    private static String value(String key) {
        String value = VALUES.get(key);
        if (value == null) throw new IllegalStateException("no Streamline layout for " + key);
        return value;
    }

    private static Map<String, String> read() {
        Map<String, String> values = new HashMap<>();
        try (InputStream file = SlLayout.class.getResourceAsStream(FILE)) {
            if (file == null) throw new IllegalStateException(FILE + " is missing");
            BufferedReader lines = new BufferedReader(new InputStreamReader(file, StandardCharsets.US_ASCII));
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                int split = line.lastIndexOf(' ');
                if (split > 0) values.put(line.substring(0, split), line.substring(split + 1).strip());
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return values;
    }
}
