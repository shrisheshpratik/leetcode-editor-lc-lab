package com.shrisheshpratik.lclab;

import com.intellij.openapi.util.IconLoader;

import javax.swing.Icon;

/** LC Lab's own icons (standalone plugin: no LeetCode Editor classes needed). */
public final class LabIcons {

    public static final Icon RUN = IconLoader.getIcon("/icons/lab_run.svg", LabIcons.class);
    public static final Icon DEBUG = IconLoader.getIcon("/icons/lab_debug.svg", LabIcons.class);
    public static final Icon TOOL_WINDOW = IconLoader.getIcon("/icons/lclab.svg", LabIcons.class);

    private LabIcons() {
    }
}
