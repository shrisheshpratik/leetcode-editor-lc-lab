package com.shrisheshpratik.lclab;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.ScriptRunnerUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ProjectRootManager;
import com.jetbrains.python.sdk.PythonSdkType;
import com.jetbrains.python.sdk.PythonSdkUtil;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Runs the current problem file on the local interpreter through the LC Lab
 * harness and returns the parsed JSON report.
 */
public final class LabRunner {

    public interface Callback {
        /**
         * Always called on the EDT.
         *
         * @param report parsed harness report, or null when the run failed
         * @param error  human-readable failure, or null
         */
        void finished(JSONObject report, String error);
    }

    private LabRunner() {
    }

    public static Sdk findSdk(Project project, LabContext context) {
        Module module = ModuleUtilCore.findModuleForFile(context.file, project);
        if (module != null) {
            Sdk sdk = PythonSdkUtil.findPythonSdk(module);
            if (sdk != null) {
                return sdk;
            }
        }
        Sdk projectSdk = ProjectRootManager.getInstance(project).getProjectSdk();
        if (projectSdk != null && projectSdk.getSdkType() instanceof PythonSdkType) {
            return projectSdk;
        }
        for (Sdk sdk : ProjectJdkTable.getInstance().getAllJdks()) {
            if (sdk.getSdkType() instanceof PythonSdkType) {
                return sdk;
            }
        }
        return null;
    }

    public static String interpreter(Project project, LabContext context) {
        Sdk sdk = findSdk(project, context);
        if (sdk == null) {
            return null;
        }
        String home = sdk.getHomePath();
        if (StringUtils.isBlank(home)) {
            return null;
        }
        if (new File(home).isFile()) {
            return home;
        }
        String resolved = PythonSdkUtil.getPythonExecutable(home);
        return resolved == null ? null : resolved;
    }

    /** Lists cases without executing the solution. */
    public static void list(LabContext context, Callback callback) {
        execute(context, "list", callback);
    }

    public static void run(LabContext context, Integer caseNumber, Callback callback) {
        execute(context, caseNumber == null ? "run" : "run:" + caseNumber, callback);
    }

    private static void execute(LabContext context, String action, Callback callback) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            JSONObject report = null;
            String error = null;
            try {
                String python = interpreter(context.project, context);
                if (python == null) {
                    throw new IllegalStateException(
                            "No Python interpreter found. Set one in Settings -> Project -> Python Interpreter.");
                }
                Path harness = LabFiles.harness(context.project, context.filePath);
                Path cases = LabFiles.casesFile(context.project, context.filePath, context.slug);

                GeneralCommandLine command = new GeneralCommandLine(python, harness.toString(), context.filePath);
                command.addParameters("--json", "--no-fail-exit", "--cases", cases.toString());
                if ("list".equals(action)) {
                    command.addParameters("--list");
                } else if (action.startsWith("run:")) {
                    command.addParameters("--case", action.substring("run:".length()));
                }
                command.setCharset(StandardCharsets.UTF_8);
                command.setWorkDirectory(Paths.get(context.filePath).getParent().toString());

                String stdout = ScriptRunnerUtil.getProcessOutput(
                        command, ScriptRunnerUtil.STDOUT_OUTPUT_KEY_FILTER, 120_000L);
                if (StringUtils.isBlank(stdout)) {
                    throw new IllegalStateException("The harness produced no output.");
                }
                String text = stdout.trim();
                if (text.startsWith("\uFEFF")) {
                    text = text.substring(1);
                }
                int start = text.indexOf('{');
                int end = text.lastIndexOf('}');
                if (start < 0 || end <= start) {
                    throw new IllegalStateException("Unexpected harness output:\n" + text);
                }
                report = JSON.parseObject(text.substring(start, end + 1));
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            JSONObject finalReport = report;
            String finalError = error;
            ApplicationManager.getApplication().invokeLater(() -> callback.finished(finalReport, finalError));
        });
    }
}
