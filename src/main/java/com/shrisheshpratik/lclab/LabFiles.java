package com.shrisheshpratik.lclab;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.intellij.openapi.project.Project;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * Files used by LC Lab. Everything lives in {@code <project>/.lc-lab}:
 *
 * <pre>
 * .lc-lab/_lc.py            the local harness (extracted from the plugin)
 * .lc-lab/cases/&lt;slug&gt;.json  custom cases, one file per problem
 * .lc-lab/state.json        which case the Debug button targets
 * </pre>
 *
 * The problem file itself is never modified, so submissions stay clean by
 * construction.
 */
public final class LabFiles {

    public static final String HARNESS_RESOURCE = "/lab/_lc.py";

    private LabFiles() {
    }

    public static Path labDir(Project project, String problemPath) {
        Path problem = Paths.get(problemPath).toAbsolutePath().normalize();
        Path base = project.getBasePath() == null ? null : Paths.get(project.getBasePath()).toAbsolutePath().normalize();
        Path root = base != null && problem.startsWith(base) ? base : problem.getParent();
        return root.resolve(".lc-lab");
    }

    /**
     * Extracts the bundled harness next to the project (or next to the problem
     * file when the project root is not an ancestor). Rewrites it only when the
     * bundled copy changed, so repeated runs do not churn the file.
     */
    public static Path harness(Project project, String problemPath) {
        Path dir = labDir(project, problemPath);
        Path target = dir.resolve("_lc.py");
        try {
            Files.createDirectories(dir);
            byte[] bytes = readResource();
            if (!Files.exists(target) || !Arrays.equals(Files.readAllBytes(target), bytes)) {
                Path tmp = dir.resolve("_lc.py.tmp");
                Files.write(tmp, bytes);
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    Files.deleteIfExists(tmp);
                    throw e;
                }
            }
            return target;
        } catch (IOException e) {
            throw new IllegalStateException("Could not prepare LC Lab in " + dir + ": " + e.getMessage(), e);
        }
    }

    private static byte[] readResource() throws IOException {
        try (InputStream in = LabFiles.class.getResourceAsStream(HARNESS_RESOURCE)) {
            if (in == null) {
                throw new IOException("plugin resource " + HARNESS_RESOURCE + " is missing");
            }
            return in.readAllBytes();
        }
    }

    public static Path casesFile(Project project, String problemPath, String slug) {
        return labDir(project, problemPath).resolve("cases").resolve(slug + ".json");
    }

    public static Path stateFile(Project project, String problemPath) {
        return labDir(project, problemPath).resolve("state.json");
    }

    public static JSONObject readJson(Path path, JSONObject fallback) {
        try {
            return JSON.parseObject(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return fallback;
        }
    }

    public static void writeJson(Path path, JSONObject value) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, (JSON.toJSONString(value, true) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Reads the raw authored case list, preserving the exact shape the user
     * wrote (object args vs positional array, optional expected).
     */
    public static JSONArray readCaseArray(Path path) {
        try {
            String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            Object parsed = JSON.parse(text);
            Object cases = parsed instanceof JSONObject ? ((JSONObject) parsed).get("cases") : parsed;
            if (cases instanceof JSONArray) {
                return (JSONArray) cases;
            }
        } catch (Exception ignored) {
            // A missing or broken file simply means "no custom cases yet".
        }
        return new JSONArray();
    }

    public static void writeCaseArray(Path path, JSONArray cases) throws IOException {
        JSONObject payload = new JSONObject(true);
        payload.put("cases", cases);
        writeJson(path, payload);
    }
}
