package com.shrisheshpratik.lclab;

import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ArrayUtil;
import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The LeetCode problem file LC Lab is currently looking at.
 *
 * <p>Standalone resolution: LC Lab is a complementary plugin that works
 * alongside any LeetCode Editor version, so it does not read that plugin's
 * internal file-to-question mapping. A file counts as a problem file when its
 * name follows the editor's {@code [123]Title.py} convention or its header
 * carries the LeetCode examples / submit-region markers. Title and slug are
 * derived from the file name, which matches the slug LeetCode Editor itself
 * would assign for its spaced titles ("Backspace String Compare" ->
 * "backspace-string-compare"), so existing {@code .lc-lab} cases carry over.
 */
public final class LabContext {

    private static final Pattern NUMBERED_NAME = Pattern.compile("^\\[\\d+]\\s*.*\\.py$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER_PREFIX = Pattern.compile("^\\[\\d+]\\s*");

    public final Project project;
    public final VirtualFile file;
    public final String filePath;
    public final String slug;
    public final String title;

    private LabContext(Project project, VirtualFile file, String slug, String title) {
        this.project = project;
        this.file = file;
        this.filePath = file.getPath();
        this.slug = slug;
        this.title = title;
    }

    public static LabContext current(Project project) {
        return fromFile(project, ArrayUtil.getFirstElement(FileEditorManager.getInstance(project).getSelectedFiles()));
    }

    public static LabContext fromFile(Project project, VirtualFile file) {
        if (project == null || file == null || file.isDirectory() || !isProblemFile(project, file)) {
            return null;
        }
        String title = file.getNameWithoutExtension();
        return new LabContext(project, file, slugify(title), title);
    }

    /** True when the file looks like a LeetCode Editor Python problem file. */
    public static boolean isProblemFile(Project project, VirtualFile file) {
        if (project == null || file == null || file.isDirectory()) {
            return false;
        }
        String name = file.getName();
        if (!name.toLowerCase(Locale.ROOT).endsWith(".py")) {
            return false;
        }
        if (NUMBERED_NAME.matcher(name).matches()) {
            return true;
        }
        // Renamed files: fall back to the header the editor writes.
        try {
            byte[] bytes = file.contentsToByteArray();
            int limit = Math.min(bytes.length, 16 * 1024);
            String head = new String(bytes, 0, limit, StandardCharsets.UTF_8);
            return head.contains("leetcode submit region")
                    || head.contains("@lc code=start")
                    || (head.contains("Example") && head.contains("Input:"));
        } catch (Exception ignored) {
            return false;
        }
    }

    /** "Backspace String Compare" / "TwoSum" / "[1]Two Sum" -> url slug. */
    static String slugify(String title) {
        String base = NUMBER_PREFIX.matcher(title).replaceFirst("");
        StringBuilder spaced = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (i > 0 && Character.isUpperCase(c)) {
                char prev = base.charAt(i - 1);
                boolean boundary = Character.isLowerCase(prev) || Character.isDigit(prev)
                        || (i + 1 < base.length() && Character.isLowerCase(base.charAt(i + 1))
                        && Character.isUpperCase(prev));
                if (boundary) {
                    spaced.append(' ');
                }
            }
            spaced.append(c);
        }
        String slug = spaced.toString().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        return StringUtils.isBlank(slug) ? "problem" : slug;
    }
}
