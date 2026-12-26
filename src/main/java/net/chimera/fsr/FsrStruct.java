// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.upscale.UpscaleFrame;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memCopy;
import static org.lwjgl.system.MemoryUtil.memPutAddress;
import static org.lwjgl.system.MemoryUtil.memPutByte;
import static org.lwjgl.system.MemoryUtil.memPutFloat;
import static org.lwjgl.system.MemoryUtil.memPutInt;
import static org.lwjgl.system.MemoryUtil.memPutLong;
import static org.lwjgl.vulkan.VK10.*;

/**
 * One of AMD's API structs, written into zeroed memory field by field in its header's order. Each field starts at the
 * next multiple of its own size, as in C; FsrStructTest holds the result against AMD's headers.
 */
final class FsrStruct {
    /** FfxApiResourceState. */
    static final int UNORDERED_ACCESS = 1 << 1;
    static final int COMPUTE_READ = 1 << 2;
    /** FfxApiResourceUsage. */
    private static final int USAGE_STORAGE = 1 << 1;
    private static final int USAGE_DEPTH = 1 << 2;
    private static final int USAGE_STENCIL = 1 << 5;
    /** FfxApiResourceType. */
    private static final int TEXTURE_2D = 2;

    private final long address;
    private final int size;
    private int at;

    /** The struct of {@code size} bytes at {@code address}, headed by its {@code type} and the {@code next} struct. */
    FsrStruct(long address, int size, long type, long next) {
        this.address = address;
        this.size = size;
        word(type).pointer(next);
    }

    /** The struct's address, once every field is written. */
    long address() {
        if (align(8) != size) throw new IllegalStateException(at + " bytes written of " + size);
        return address;
    }

    FsrStruct word(long value) {
        memPutLong(field(8), value);
        return this;
    }

    FsrStruct pointer(long value) {
        memPutAddress(field(8), value);
        return this;
    }

    FsrStruct number(int value) {
        memPutInt(field(4), value);
        return this;
    }

    FsrStruct real(float value) {
        memPutFloat(field(4), value);
        return this;
    }

    /** A struct of another header's, {@code bytes} long and laid out as a pointer. */
    FsrStruct bytes(long from, int bytes) {
        int offset = align(8);
        if (offset + bytes > size) throw new IllegalStateException("a struct past the struct's " + size + " bytes");
        memCopy(from, address + offset, bytes);
        at = offset + bytes;
        return this;
    }

    FsrStruct flag(boolean value) {
        memPutByte(field(1), (byte) (value ? 1 : 0));
        return this;
    }

    /** An FfxApiResource for {@code image} in {@code state}, or the empty one that leaves an optional input out. */
    FsrStruct resource(UpscaleFrame.Image image, int state) {
        if (image == null) {
            pointer(NULL);
            for (int empty = 0; empty < 9; empty++) number(0);
        } else {
            int format = format(image.format());
            if (format == 0) throw new IllegalArgumentException("FSR can't read Vulkan format " + image.format());
            int usage = (state == UNORDERED_ACCESS ? USAGE_STORAGE : 0) | depthUsage(image.format());
            pointer(image.image()).number(TEXTURE_2D).number(format).number(image.width())
                    .number(image.height()).number(1).number(1).number(0).number(usage).number(state);
        }
        at = align(8);
        return this;
    }

    private static int depthUsage(int format) {
        return switch (format) {
            case VK_FORMAT_D16_UNORM, VK_FORMAT_X8_D24_UNORM_PACK32, VK_FORMAT_D32_SFLOAT -> USAGE_DEPTH;
            case VK_FORMAT_D24_UNORM_S8_UINT, VK_FORMAT_D32_SFLOAT_S8_UINT -> USAGE_DEPTH | USAGE_STENCIL;
            default -> 0;
        };
    }

    /** The FfxApiSurfaceFormat of the formats Chimera hands FSR; 0, unknown, for any other. */
    static int format(int format) {
        return switch (format) {
            case VK_FORMAT_R32G32B32A32_SFLOAT -> 3;
            case VK_FORMAT_R16G16B16A16_SFLOAT -> 4;
            case VK_FORMAT_X8_D24_UNORM_PACK32, VK_FORMAT_D24_UNORM_S8_UINT -> 8;
            case VK_FORMAT_R8G8B8A8_UNORM -> 10;
            case VK_FORMAT_B8G8R8A8_UNORM -> 14;
            case VK_FORMAT_B10G11R11_UFLOAT_PACK32 -> 16;
            case VK_FORMAT_A2B10G10R10_UNORM_PACK32 -> 17;
            case VK_FORMAT_R16G16_SFLOAT -> 18;
            case VK_FORMAT_D16_UNORM -> 23;
            case VK_FORMAT_R32_SFLOAT, VK_FORMAT_D32_SFLOAT, VK_FORMAT_D32_SFLOAT_S8_UINT -> 28;
            default -> 0;
        };
    }

    private long field(int bytes) {
        int offset = align(bytes);
        if (offset + bytes > size) throw new IllegalStateException("a field past the struct's " + size + " bytes");
        at = offset + bytes;
        return address + offset;
    }

    private int align(int bytes) {
        return (at + bytes - 1) & -bytes;
    }
}
