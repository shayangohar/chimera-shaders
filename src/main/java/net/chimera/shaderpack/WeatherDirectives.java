// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a pack's shaders.properties does with the weather, as Iris's PackDirectives keeps it. {@code weather} is two
 * switches, each off unless "true": whether rain and snow fall, then whether rain splashes where it lands. With
 * {@code rain.depth}, off by default, rain and snow write depth, so later passes see them in depthtex0.
 */
public record WeatherDirectives(boolean falls, boolean splashes, boolean rainDepth, List<String> deviations) {
    public static final WeatherDirectives DEFAULTS = new WeatherDirectives(true, true, false, List.of());

    public WeatherDirectives {
        deviations = deviations == null ? List.of() : List.copyOf(deviations);
    }

    static WeatherDirectives fromProperties(Map<String, String> properties) {
        List<String> deviations = new ArrayList<>();
        boolean rainDepth = PackBooleanDirective.read(properties, "rain.depth", DEFAULTS.rainDepth(), deviations,
                "WEATHER_DIRECTIVE_MALFORMED:rain.depth");
        String[] weather = properties.getOrDefault("weather", "true").trim().split(" ");
        return new WeatherDirectives(weather[0].equals("true"), weather.length < 2 || weather[1].equals("true"),
                rainDepth, deviations);
    }
}
