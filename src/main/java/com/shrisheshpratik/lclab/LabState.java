package com.shrisheshpratik.lclab;

import com.alibaba.fastjson.JSONObject;
import com.intellij.openapi.project.Project;

import java.nio.file.Path;

/**
 * Per-workspace LC Lab state: which case number the Debug button targets.
 * Stored in {@code .lc-lab/state.json} so it survives restarts.
 */
public final class LabState {

    private LabState() {
    }

    public static synchronized Integer armed(Project project, String problemPath, String slug) {
        Path file = LabFiles.stateFile(project, problemPath);
        JSONObject state = LabFiles.readJson(file, new JSONObject());
        JSONObject armed = state.getJSONObject("armed");
        return armed == null ? null : armed.getInteger(slug);
    }

    public static synchronized void setArmed(Project project, String problemPath, String slug, Integer caseNumber) {
        Path file = LabFiles.stateFile(project, problemPath);
        JSONObject state = LabFiles.readJson(file, new JSONObject());
        state.put("version", 1);
        JSONObject armed = state.getJSONObject("armed");
        if (armed == null) {
            armed = new JSONObject();
            state.put("armed", armed);
        }
        if (caseNumber == null) {
            armed.remove(slug);
        } else {
            armed.put(slug, caseNumber);
        }
        try {
            LabFiles.writeJson(file, state);
        } catch (Exception ignored) {
            // State is a convenience; never block a run because it cannot be saved.
        }
    }
}
