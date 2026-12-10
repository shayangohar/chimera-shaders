// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/** NVIDIA Reflex's low latency mode; BOOST also keeps the GPU clocked up. */
public enum ReflexMode {
    OFF(Streamline.REFLEX_OFF), ON(Streamline.REFLEX_LOW_LATENCY), BOOST(Streamline.REFLEX_BOOST);

    /** sl::ReflexMode. */
    final int value;

    ReflexMode(int value) {
        this.value = value;
    }
}
