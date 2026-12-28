// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

/** The FSR the player picks. */
public enum FsrVersion {
    AUTO, FSR4, FSR3;

    /** What this upscales with on a card that has {@code hardware} for FSR 4 or not; without, FSR 4 is far slower. */
    FsrVersion on(boolean hardware) {
        return this != AUTO ? this : hardware ? FSR4 : FSR3;
    }
}
