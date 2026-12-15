package com.shrisheshpratik.lclab;

import com.intellij.execution.ProgramRunnerUtil;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.jetbrains.python.run.PythonConfigurationType;
import com.jetbrains.python.run.PythonRunConfiguration;
import org.apache.commons.lang3.StringUtils;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Starts PyCharm's real Python debugger on the harness, pinned to one case.
 * Because the harness imports the problem file from its actual path,
 * breakpoints inside {@code class Solution} bind normally.
 */
public final class LabDebugger {

    private LabDebugger() {
    }

    public static void debug(LabContext context, int caseNumber) {
        Project project = context.project;
        Sdk sdk = LabRunner.findSdk(project, context);
        if (sdk == null) {
            throw new IllegalStateException(
                    "No Python interpreter found. Set one in Settings -> Project -> Python Interpreter.");
        }

        Path harness = LabFiles.harness(project, context.filePath);
        Path cases = LabFiles.casesFile(project, context.filePath, context.slug);
        String workingDir = Paths.get(context.filePath).getParent().toString();

        PythonConfigurationType type = PythonConfigurationType.getInstance();
        RunnerAndConfigurationSettings settings;
        PythonRunConfiguration configuration;
        try {
            configuration = createConfigurationModern(type, project, "LC Lab \u2014 " + context.title);
            settings = RunManager.getInstance(project).createConfiguration(configuration, type.getFactory());
        } catch (NoSuchMethodException modernMissing) {
            // Older IDEs: ConfigurationFactory.createConfiguration(String)
            // returns ready-to-use settings wrapping a fresh configuration.
            try {
                settings = createConfigurationLegacy(type, "LC Lab \u2014 " + context.title);
            } catch (Exception legacyFailed) {
                throw new IllegalStateException("Could not create a Python run configuration.", legacyFailed);
            }
            configuration = (PythonRunConfiguration) settings.getConfiguration();
        } catch (Exception modernFailed) {
            throw new IllegalStateException("Could not create a Python run configuration.", modernFailed);
        }
        configuration.setScriptName(harness.toString());
        configuration.setScriptParameters(
                quote(context.filePath)
                        + " --case " + caseNumber
                        + " --cases " + quote(cases.toString()));
        configuration.setWorkingDirectory(workingDir);
        configuration.setSdk(sdk);
        configuration.setUseModuleSdk(false);
        configuration.setAddContentRoots(true);
        configuration.setAddSourceRoots(true);

        Module module = ModuleUtilCore.findModuleForFile(context.file, project);
        if (module != null) {
            configuration.setModule(module);
        }

        settings.setTemporary(true);
        ProgramRunnerUtil.executeConfiguration(settings, DefaultDebugExecutor.getDebugExecutorInstance());
    }

    /**
     * Newer IDEs (2025+): build a configuration from a template. Accessed
     * reflectively so this binary also runs on IDEs where the single-String
     * factory method below is the only one present (and vice versa).
     */
    private static PythonRunConfiguration createConfigurationModern(
            PythonConfigurationType type, Project project, String name) throws Exception {
        Object factory = type.getFactory();
        Method createTemplate = factory.getClass().getMethod("createTemplateConfiguration", Project.class);
        Object template = createTemplate.invoke(factory, project);
        for (Method method : factory.getClass().getMethods()) {
            if (method.getName().equals("createConfiguration")
                    && method.getParameterCount() == 2
                    && method.getParameterTypes()[0] == String.class) {
                return (PythonRunConfiguration) method.invoke(factory, name, template);
            }
        }
        throw new NoSuchMethodException("createConfiguration(String, template)");
    }

    /** Older IDEs: {@code ConfigurationFactory.createConfiguration(String)}. */
    private static RunnerAndConfigurationSettings createConfigurationLegacy(
            PythonConfigurationType type, String name) throws Exception {
        Object factory = type.getFactory();
        Method create = factory.getClass().getMethod("createConfiguration", String.class);
        return (RunnerAndConfigurationSettings) create.invoke(factory, name);
    }

    private static String quote(String value) {
        if (StringUtils.isBlank(value)) {
            return "\"\"";
        }
        return "\"" + value.replace("\"", "\\\"") + "\"";
    }
}
