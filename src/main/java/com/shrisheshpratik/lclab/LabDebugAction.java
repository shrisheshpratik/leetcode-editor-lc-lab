package com.shrisheshpratik.lclab;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/**
 * "LC Debug": opens LC Lab and starts the Python debugger on the pinned
 * case (or the selected row when nothing is pinned yet).
 */
public class LabDebugAction extends AnAction {

    public LabDebugAction() {
        super("LC Debug", "Debug the pinned LC Lab case in this problem file", LabIcons.DEBUG);
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        boolean available = LabContext.current(event.getProject()) != null;
        event.getPresentation().setEnabledAndVisible(available);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        if (project == null) {
            return;
        }
        LabPanel panel = LabToolWindowFactory.show(project);
        if (panel != null) {
            panel.debugFromAction();
        }
    }
}
