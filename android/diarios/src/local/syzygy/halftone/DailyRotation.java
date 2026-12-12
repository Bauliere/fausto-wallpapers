package local.syzygy.halftone;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;

/** One civil day begins at the local 05:00 boundary, even across DST. */
final class DailyRotation {
    enum Scene { CRT, JR }
    static final List<Scene> SCENES = List.of(Scene.CRT, Scene.JR);
    static final List<String> COLORS = List.of("oh-no-syzygy", "gris-violeta",
            "plata-sobre-negro", "dante-technicolor-light", "dante-technicolor-dark");
    private static final LocalTime START = LocalTime.of(5, 0);
    final long day;
    final Scene scene;
    final String palette, launcherPalette;

    DailyRotation(long day, Scene scene, String palette, String launcherPalette) {
        this.day = day;
        this.scene = scene;
        this.palette = COLORS.contains(palette) ? palette : COLORS.get(0);
        this.launcherPalette = launcherPalette;
    }

    static LocalDate date(ZonedDateTime now) {
        return now.toLocalTime().isBefore(START) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
    }

    static ZonedDateTime nextBoundary(ZonedDateTime now) {
        return date(now).plusDays(1).atTime(START).atZone(now.getZone());
    }

    DailyRotation at(long nextDay) {
        if (nextDay == day) return this;
        long steps = nextDay - day;
        return new DailyRotation(nextDay, advance(SCENES, scene, steps),
                advance(COLORS, palette, steps), launcherPalette);
    }

    private static <T> T advance(List<T> values, T previous, long steps) {
        return values.get(Math.floorMod(values.indexOf(previous) + steps, values.size()));
    }

    DailyRotation fromLauncher(String theme) {
        if (!COLORS.contains(theme) || theme.equals(launcherPalette)) return this;
        // A first sync establishes the baseline. Further changes come from the button.
        return new DailyRotation(day, scene, launcherPalette.isEmpty() ? palette : theme, theme);
    }
}
