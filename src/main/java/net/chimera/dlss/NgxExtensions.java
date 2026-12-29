// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The Vulkan extensions NGX wants for DLSS, known ahead: asking it before the device exists has it start and shut down
 * again, over a second at every launch. NGX is asked once it runs, and what a later one wants besides is remembered.
 */
final class NgxExtensions {
    /** As NGX of DLSS 310.9.16 names them. */
    static final List<String> INSTANCE = List.of("VK_KHR_get_physical_device_properties2");
    static final List<String> DEVICE = List.of("VK_NVX_binary_import", "VK_NVX_image_view_handle",
            "VK_KHR_buffer_device_address", "VK_KHR_push_descriptor");

    /** What the instance and device were made without: nothing, what they could have had, or what isn't on offer. */
    enum Gap { NONE, UNTIL_RESTART, DRIVER }

    private NgxExtensions() {}

    /** Those of the {@code known} and {@code remembered} that are {@code offered}, for an instance or device. */
    static List<String> toEnable(List<String> known, Collection<String> remembered, Predicate<String> offered) {
        Set<String> names = new LinkedHashSet<>(known);
        names.addAll(remembered);
        return names.stream().filter(offered).toList();
    }

    /** Of what NGX has {@code asked} for, what is not {@code enabled}. */
    static List<String> lacking(Collection<String> asked, Set<String> enabled) {
        return asked.stream().filter(name -> !enabled.contains(name)).distinct().toList();
    }

    static Gap gap(List<String> lacking, Predicate<String> offered) {
        if (lacking.isEmpty()) return Gap.NONE;
        return lacking.stream().allMatch(offered) ? Gap.UNTIL_RESTART : Gap.DRIVER;
    }
}
