// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** The NVIDIA libraries Frame Generation loads, as Streamline SDK 2.14.16 ships them. */
public final class StreamlineLibraries {
    public static final String VERSION = "2.14.16";

    /**
     * One library in the SDK's bin/x64. {@code exact} ones are Streamline itself, which Chimera calls by this
     * version's layouts, so only these very files load; the rest NGX and Reflex may load newer. The library sits
     * deflated in the SDK's release zip, {@code packed} bytes from {@code offset}.
     */
    public record Library(String name, long size, String sha256, boolean exact, long offset, long packed) {}

    public static final List<Library> ALL = List.of(
            new Library("sl.interposer.dll", 652_928,
                    "b1d7395aebd7b9722841d64dcf7433680020b6a8e421f851c16d5ba0c2182edf", true, 60_146_399, 284_521),
            new Library("sl.common.dll", 843_904,
                    "38eea3b4209afc455636ea372b5933d65fcc13becec6c84d101dcfc4d8648f75", true, 58_724_780, 390_611),
            new Library("sl.dlss_g.dll", 637_056,
                    "3ed9538df724993bea8a050195a6a78b9c8c8a566d5b05ade477aab3c390e90f", true, 59_659_917, 291_415),
            new Library("sl.reflex.dll", 388_736,
                    "443577e869352436ff7ec8f4d9c90418d3e95368436ce219261e0f4f07a38122", true, 61_287_639, 180_986),
            new Library("sl.pcl.dll", 360_064,
                    "5698c38e722318681f215c9fe68e45b9bedd51378acc699d8eee26e961e57770", true, 61_120_315, 167_273),
            new Library("nvngx_dlssg.dll", 7_506_544,
                    "8d59d49b36410dd6b62fef2503a5871d347415bd85d943fa0848563a95dd50c7", false, 54_977_042,
                    3_740_014),
            new Library("NvLowLatencyVk.dll", 57_840,
                    "2a77dc3e1c724b7eea5755be0ae7423752e79a2459fae72181a9f00e3507e5d6", false, 693_023, 28_693));

    private StreamlineLibraries() {}

    /** Whether {@code folder} holds every library, Streamline's own unchanged. */
    public static boolean ready(Path folder) {
        for (Library library : ALL) {
            Path file = folder.resolve(library.name());
            if (!Files.isRegularFile(file)) return false;
            if (library.exact() && !library.sha256().equals(sha256(file))) return false;
        }
        return true;
    }

    /** The file's SHA-256 in hex, or null when it can't be read. */
    static String sha256(Path file) {
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest())) {
            DigestInputStream hashed = (DigestInputStream) in;
            hashed.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(hashed.getMessageDigest().digest());
        } catch (IOException unreadable) {
            return null;
        }
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
