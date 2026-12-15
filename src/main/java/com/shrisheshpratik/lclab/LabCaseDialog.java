package com.shrisheshpratik.lclab;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Editor for one custom test case.
 *
 * <p>Two views of the same case: one field per solution parameter (typed by
 * the method signature) and a raw JSON view. Whichever view is visible when
 * OK is pressed wins, so the JSON view can express anything the form cannot.</p>
 */
public class LabCaseDialog extends DialogWrapper {

    private final JTabbedPane tabs = new JBTabbedPane();
    private final JTextField nameField = new JTextField();
    private final JTextField expectedField = new JTextField();
    private final JTextArea jsonArea = new JTextArea(14, 52);
    private final JBLabel jsonHint = new JBLabel(" ");
    private final Map<String, JTextField> fields = new LinkedHashMap<>();
    private final JSONArray params;
    private final String title;
    private boolean syncing;

    private JSONObject result;

    public LabCaseDialog(@Nullable Project project, String title, JSONArray params, @Nullable JSONObject initial) {
        super(project, false);
        this.title = title;
        this.params = params == null ? new JSONArray() : params;
        setTitle(title);
        nameField.setPreferredSize(new Dimension(320, nameField.getPreferredSize().height));
        expectedField.setPreferredSize(new Dimension(320, expectedField.getPreferredSize().height));
        jsonArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        jsonArea.setLineWrap(false);

        buildFields(initial);
        jsonArea.setText(initial == null ? "{\n  \"args\": {\n  }\n}" : JSON.toJSONString(initial, true));
        jsonHint.setForeground(JBColor.GRAY);

        tabs.addTab("Fields", buildForm());
        tabs.addTab("JSON", buildJsonPanel());
        tabs.addChangeListener(e -> onTabChanged());
        init();
    }

    private JComponent buildForm() {
        FormBuilder builder = FormBuilder.createFormBuilder();
        builder.addLabeledComponent(new JBLabel("Case name"), nameField);
        builder.addSeparator();
        for (JSONObject param : paramObjects()) {
            JTextField field = new JTextField();
            field.setPreferredSize(new Dimension(420, field.getPreferredSize().height));
            fields.put(param.getString("name"), field);
            String type = StringUtils.defaultString(param.getString("type"));
            String label = param.getString("name") + (type.isEmpty() ? "" : "  (" + type + ")");
            builder.addLabeledComponent(new JBLabel(label), field);
        }
        builder.addSeparator();
        builder.addLabeledComponent(new JBLabel("Expected"), expectedField);
        builder.addComponent(new JBLabel("<html><small>Leave Expected empty to only run the case. "
                + "Strings can be typed bare; lists and objects use JSON, e.g. <code>[1,2,3]</code>.</small></html>"));
        builder.addComponentFillVertically(new JBPanel<>(), 20);
        JPanel panel = builder.getPanel();
        panel.setBorder(JBUI.Borders.empty(8));
        return panel;
    }

    private JComponent buildJsonPanel() {
        JPanel panel = new JBPanel<>(new BorderLayout());
        panel.setBorder(JBUI.Borders.empty(8));
        panel.add(new JBScrollPane(jsonArea), BorderLayout.CENTER);
        panel.add(jsonHint, BorderLayout.SOUTH);
        return panel;
    }

    private java.util.List<JSONObject> paramObjects() {
        java.util.List<JSONObject> list = new java.util.ArrayList<>();
        for (int i = 0; i < params.size(); i++) {
            JSONObject param = params.getJSONObject(i);
            if (param != null && StringUtils.isNotBlank(param.getString("name"))) {
                list.add(param);
            }
        }
        return list;
    }

    private void buildFields(@Nullable JSONObject initial) {
        String name = initial == null ? "" : StringUtils.defaultString(initial.getString("name"));
        nameField.setText(name);

        JSONObject args = initial == null ? null : initial.getJSONObject("args");
        boolean positional = false;
        JSONArray positionalArgs = null;
        if (args == null && initial != null && initial.get("args") instanceof JSONArray) {
            positional = true;
            positionalArgs = initial.getJSONArray("args");
        }

        java.util.List<JSONObject> paramList = paramObjects();
        for (int i = 0; i < paramList.size(); i++) {
            JSONObject param = paramList.get(i);
            String paramName = param.getString("name");
            Object value = null;
            boolean has = false;
            if (positional && positionalArgs != null && i < positionalArgs.size()) {
                value = positionalArgs.get(i);
                has = true;
            } else if (args != null && args.containsKey(paramName)) {
                value = args.get(paramName);
                has = true;
            }
            JTextField field = fields.get(paramName);
            if (field != null && has) {
                field.setText(displayForField(value, param.getString("type")));
            }
        }

        if (initial != null && initial.containsKey("expected")) {
            expectedField.setText(LabJson.display(initial.get("expected")));
        }
    }

    private String displayForField(Object value, String type) {
        if (value == null) {
            return "";
        }
        if (value instanceof String && isStringType(type)) {
            return (String) value;
        }
        return LabJson.display(value);
    }

    private static boolean isStringType(String type) {
        String normalized = type == null ? "" : type.replace(" ", "");
        if (normalized.startsWith("Optional[") && normalized.endsWith("]")) {
            normalized = normalized.substring("Optional[".length(), normalized.length() - 1);
        }
        return "str".equals(normalized) || "string".equals(normalized);
    }

    private void onTabChanged() {
        if (syncing) {
            return;
        }
        syncing = true;
        try {
            if (tabs.getSelectedIndex() == 1) {
                try {
                    jsonArea.setText(buildFromFields().toJSONString());
                    jsonHint.setText(" ");
                } catch (Exception e) {
                    jsonArea.setText("{\n  \"args\": {\n  }\n}");
                    jsonHint.setText(e.getMessage());
                }
            } else {
                try {
                    JSONObject parsed = JSON.parseObject(jsonArea.getText());
                    if (parsed == null) {
                        throw new IllegalArgumentException("The JSON view must contain an object.");
                    }
                    fillFieldsFromJson(parsed);
                } catch (Exception e) {
                    jsonHint.setText(e.getMessage());
                    SwingUtilities.invokeLater(() -> tabs.setSelectedIndex(1));
                }
            }
        } finally {
            syncing = false;
        }
    }

    private void fillFieldsFromJson(JSONObject json) {
        nameField.setText(StringUtils.defaultString(json.getString("name")));
        Object rawArgs = json.get("args");
        java.util.List<JSONObject> paramList = paramObjects();
        for (int i = 0; i < paramList.size(); i++) {
            JSONObject param = paramList.get(i);
            String paramName = param.getString("name");
            JTextField field = fields.get(paramName);
            if (field == null) {
                continue;
            }
            Object value = null;
            boolean has = false;
            if (rawArgs instanceof JSONObject && ((JSONObject) rawArgs).containsKey(paramName)) {
                value = ((JSONObject) rawArgs).get(paramName);
                has = true;
            } else if (rawArgs instanceof JSONArray && i < ((JSONArray) rawArgs).size()) {
                value = ((JSONArray) rawArgs).get(i);
                has = true;
            }
            field.setText(has ? displayForField(value, param.getString("type")) : "");
        }
        expectedField.setText(json.containsKey("expected") ? LabJson.display(json.get("expected")) : "");
    }

    private JSONObject buildFromFields() {
        JSONObject caseObject = new JSONObject(true);
        String name = nameField.getText();
        if (StringUtils.isNotBlank(name)) {
            caseObject.put("name", name.trim());
        }

        JSONObject args = new JSONObject(true);
        for (JSONObject param : paramObjects()) {
            String paramName = param.getString("name");
            JTextField field = fields.get(paramName);
            String text = field == null ? "" : field.getText();
            boolean hasDefault = param.getBooleanValue("hasDefault");
            if (StringUtils.isBlank(text)) {
                if (hasDefault) {
                    continue;
                }
                throw new IllegalArgumentException("Parameter '" + paramName + "' needs a value.");
            }
            if (isStringType(param.getString("type"))) {
                args.put(paramName, text);
            } else {
                args.put(paramName, LabJson.parseLoose(text));
            }
        }
        caseObject.put("args", args);

        String expected = expectedField.getText();
        if (StringUtils.isNotBlank(expected)) {
            caseObject.put("expected", LabJson.parseLoose(expected));
        }
        return caseObject;
    }

    @Nullable
    @Override
    protected JComponent createCenterPanel() {
        JPanel panel = new JBPanel<>(new BorderLayout());
        panel.add(tabs, BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(620, 440));
        return panel;
    }

    @Override
    protected void doOKAction() {
        try {
            if (tabs.getSelectedIndex() == 1) {
                JSONObject parsed = JSON.parseObject(jsonArea.getText());
                if (parsed == null || !(parsed.get("args") instanceof JSONObject || parsed.get("args") instanceof JSONArray)) {
                    throw new IllegalArgumentException("The JSON view needs an \"args\" object or array.");
                }
                result = parsed;
            } else {
                result = buildFromFields();
            }
            super.doOKAction();
        } catch (Exception e) {
            Messages.showErrorDialog(getContentPanel(), e.getMessage(), "Invalid case");
        }
    }

    @Nullable
    public JSONObject getCaseObject() {
        return result;
    }
}
