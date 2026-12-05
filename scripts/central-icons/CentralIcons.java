import com.android.ide.common.vectordrawable.Svg2Vector;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Converts iOS's Central icon set (FlipcashUI's `UI.xcassets/central/<Name>.imageset/<Name>.svg`) to
 * `ic_central_<snake_case>.xml` vector drawables in ui/resources, and writes the `CentralIcon` enum
 * that names them. The [LIGHT] glyphs also convert from the 1.5 px set beside it
 * (`UI.xcassets/central-light/`) to `ic_central_light_<snake_case>.xml`, the enum's `light`. Run it
 * through `convert.sh` beside this file, which puts the Android SDK's Svg2Vector on the classpath.
 *
 * Usage: java -cp <sdk-common and its deps> CentralIcons.java <central dir> <repo root>
 */
public class CentralIcons {

    /** Glyphs that point along the reading direction, so they flip in a right-to-left layout. */
    static final Set<String> MIRRORED = Set.of(
        "ArrowBoxLeft",
        "ArrowLeft",
        "ArrowRight",
        "ArrowShareLeft",
        "ArrowShareLeftFilled",
        "ArrowShareRight",
        "ChevronLeftMedium",
        "ChevronRightMedium",
        "PaperPlaneTopRight",
        "Send"
    );

    /**
     * Glyphs that also ship in the 1.5 px set: the large mark at a tray's top left (iOS's
     * `Image.trayIcon`), where the 2 px set reads heavy. Only the tray set, not all 81.
     */
    static final Set<String> LIGHT = Set.of(
        "Bell2Off",
        "BellOff",
        "CircleCheck",
        "CircleInfo",
        "ExclamationCircle",
        "Lock"
    );

    static final String INK = "#FF000000";
    static final String DRAWABLE_DIR = "ui/resources/src/androidMain/res/drawable";
    static final String ENUM_FILE =
        "ui/resources/src/commonMain/kotlin/com/getcode/util/resources/icons/CentralIcon.kt";
    static final Pattern TOKEN = Pattern.compile("[A-Z][a-z]*|\\d+x\\d+|\\d+|[a-z]+");

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("Usage: CentralIcons <central dir> <repo root>");
            System.exit(2);
        }
        Path central = Path.of(args[0]);
        Path repo = Path.of(args[1]);
        Path drawables = repo.resolve(DRAWABLE_DIR);

        List<String> names = new ArrayList<>();
        try (Stream<Path> sets = Files.list(central)) {
            sets.map(p -> p.getFileName().toString())
                .filter(n -> n.endsWith(".imageset"))
                .map(n -> n.substring(0, n.length() - ".imageset".length()))
                .sorted()
                .forEach(names::add);
        }
        if (names.isEmpty()) fail("no .imageset folders in " + central);
        for (String mirrored : MIRRORED) {
            if (!names.contains(mirrored)) fail("MIRRORED names " + mirrored + ", which is not in " + central);
        }
        for (String light : LIGHT) {
            if (!names.contains(light)) fail("LIGHT names " + light + ", which is not in " + central);
        }
        Path centralLight = central.resolveSibling("central-light");

        try (Stream<Path> old = Files.list(drawables)) {
            for (Path p : (Iterable<Path>) old::iterator) {
                if (p.getFileName().toString().startsWith("ic_central_")) Files.delete(p);
            }
        }

        List<String> problems = new ArrayList<>();
        for (String name : names) {
            Path svg = central.resolve(name + ".imageset").resolve(name + ".svg");
            if (!Files.exists(svg)) {
                problems.add(name + ": no " + svg.getFileName());
                continue;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            String error = Svg2Vector.parseSvgToXml(svg, out);
            if (error != null && !error.isEmpty()) problems.add(name + ": " + error.trim());
            String xml = finish(name, out.toString(StandardCharsets.UTF_8), problems);
            Files.writeString(drawables.resolve(resourceName(name) + ".xml"), xml, StandardCharsets.UTF_8);
            if (LIGHT.contains(name)) {
                Path lightSvg = centralLight.resolve(name + ".imageset").resolve(name + ".svg");
                if (!Files.exists(lightSvg)) {
                    problems.add(name + ": no light " + lightSvg);
                    continue;
                }
                ByteArrayOutputStream lightOut = new ByteArrayOutputStream();
                String lightError = Svg2Vector.parseSvgToXml(lightSvg, lightOut);
                if (lightError != null && !lightError.isEmpty()) problems.add(name + " (light): " + lightError.trim());
                String lightXml = finish(name, lightOut.toString(StandardCharsets.UTF_8), problems);
                Files.writeString(drawables.resolve(lightResourceName(name) + ".xml"), lightXml, StandardCharsets.UTF_8);
            }
        }
        if (!problems.isEmpty()) fail(String.join("\n", problems));

        Path enumFile = repo.resolve(ENUM_FILE);
        Files.createDirectories(enumFile.getParent());
        Files.writeString(enumFile, enumSource(names), StandardCharsets.UTF_8);
        System.out.println("Wrote " + names.size() + " vectors to " + DRAWABLE_DIR + " and " + ENUM_FILE);
    }

    /** Makes Svg2Vector's output tintable: one opaque ink, no transparent fills, mirroring where it applies. */
    static String finish(String name, String xml, List<String> problems) {
        if (!xml.contains("android:viewportWidth=\"24\"") || !xml.contains("android:viewportHeight=\"24\"")) {
            problems.add(name + ": viewport is not 24x24");
        }
        String result = xml
            .replaceAll("\\n\\s*android:fillColor=\"#00000000\"", "")
            .replace("\"#000000\"", "\"" + INK + "\"")
            .replace("\"#000\"", "\"" + INK + "\"");
        Matcher colors = Pattern.compile("android:(fill|stroke)Color=\"([^\"]*)\"").matcher(result);
        while (colors.find()) {
            if (!colors.group(2).equals(INK)) problems.add(name + ": unexpected colour " + colors.group(2));
        }
        if (MIRRORED.contains(name)) {
            result = result.replace(
                "android:viewportHeight=\"24\">",
                "android:viewportHeight=\"24\"\n    android:autoMirrored=\"true\">"
            );
            if (!result.contains("android:autoMirrored=\"true\"")) problems.add(name + ": could not add autoMirrored");
        }
        return result.endsWith("\n") ? result : result + "\n";
    }

    /** `DotGrid1x3Horizontal` becomes `ic_central_dot_grid_1x3_horizontal`. */
    static String resourceName(String name) {
        Matcher m = TOKEN.matcher(name);
        List<String> parts = new ArrayList<>();
        int end = 0;
        while (m.find()) {
            if (m.start() != end) fail("cannot split " + name);
            parts.add(m.group().toLowerCase());
            end = m.end();
        }
        if (end != name.length()) fail("cannot split " + name);
        return "ic_central_" + String.join("_", parts);
    }

    /** `Lock` becomes `ic_central_light_lock`. */
    static String lightResourceName(String name) {
        return resourceName(name).replaceFirst("^ic_central_", "ic_central_light_");
    }

    /** iOS's case name: the asset name with its first letter lowered. */
    static String caseName(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    static String enumSource(List<String> names) {
        StringBuilder s = new StringBuilder();
        s.append("// Generated by scripts/central-icons/convert.sh from iOS's Central icon set. Edit the script, not this file.\n");
        s.append("package com.getcode.util.resources.icons\n\n");
        s.append("import com.getcode.util.resources.Res\n");
        java.util.TreeSet<String> imports = new java.util.TreeSet<>();
        for (String name : names) {
            imports.add(resourceName(name));
            if (LIGHT.contains(name)) imports.add(lightResourceName(name));
        }
        for (String resource : imports) {
            s.append("import com.getcode.util.resources.").append(resource).append('\n');
        }
        s.append("import org.jetbrains.compose.resources.DrawableResource\n\n");
        s.append("/**\n");
        s.append(" * The Central icon set (2 px stroke, rounded, 24 viewport), one entry per case of iOS's `Icon`\n");
        s.append(" * enum under the same name. [rawValue] is the iOS asset path and the shared tokens' `icons.names`\n");
        s.append(" * value; [res] is the `ic_central_*` vector, tinted by whoever draws it. [light] is the 1.5 px\n");
        s.append(" * `ic_central_light_*` vector (iOS's `central-light` asset), only for the glyphs a tray shows large.\n");
        s.append(" */\n");
        s.append("@Suppress(\"EnumEntryName\", \"ktlint:standard:enum-entry-name-case\")\n");
        s.append("enum class CentralIcon(\n");
        s.append("    val rawValue: String,\n");
        s.append("    val res: DrawableResource,\n");
        s.append("    val light: DrawableResource? = null,\n");
        s.append(") {\n");
        for (String name : names) {
            s.append("    ").append(caseName(name))
                .append("(\"central/").append(name).append("\", Res.drawable.")
                .append(resourceName(name));
            if (LIGHT.contains(name)) s.append(", Res.drawable.").append(lightResourceName(name));
            s.append("),\n");
        }
        s.append("}\n");
        return s.toString();
    }

    static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }
}
