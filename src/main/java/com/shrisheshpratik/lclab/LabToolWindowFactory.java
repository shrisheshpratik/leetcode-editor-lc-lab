package com.shrisheshpratik.lclab;

import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManager;
import org.jetbrains.annotations.NotNull;

/**
 * Tool window that hosts {@link LabPanel}. Kept separate from the plugin's
 * LeetCode navigator window so the case table stays visible while the
 * question panel is collapsed.
 */
public class LabToolWindowFactory implements ToolWindowFactory, DumbAware {

    public static final String ID = "LC Lab";

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        LabPanel panel = new LabPanel(project);
        Content content = ContentFactory.getInstance().createContent(panel, "", false);
        content.setDisposer(panel);
        toolWindow.getContentManager().addContent(content);
    }

    /**
     * Returns the live panel, creating the tool window content on first use.
     */
    public static LabPanel show(@NotNull Project project) {
        ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ID);
        if (toolWindow == null) {
            return null;
        }
        LabPanel panel = findPanel(toolWindow);
        if (panel == null) {
            toolWindow.show();
            panel = findPanel(toolWindow);
        }
        return panel;
    }

    private static LabPanel findPanel(ToolWindow toolWindow) {
        ContentManager manager = toolWindow.getContentManagerIfCreated();
        if (manager == null) {
            return null;
        }
        for (Content content : manager.getContents()) {
            if (content.getComponent() instanceof LabPanel) {
                return (LabPanel) content.getComponent();
            }
        }
        return null;
    }
}
