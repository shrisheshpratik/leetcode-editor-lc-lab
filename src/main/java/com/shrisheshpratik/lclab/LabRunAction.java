package com.shrisheshpratik.lclab;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/**
 * "LC Run": opens LC Lab and runs every case locally.
 */
public class LabRunAction extends AnAction {

    public LabRunAction() {
        super("LC Run", "Run this problem locally with LC Lab", LabIcons.RUN);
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
            panel.runAllFromAction();
        }
    }
}
