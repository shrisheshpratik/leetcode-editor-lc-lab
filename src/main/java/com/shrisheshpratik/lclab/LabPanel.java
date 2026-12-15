package com.shrisheshpratik.lclab;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.event.ListSelectionEvent;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LC Lab: local run/debug for the problem file that is open in the editor.
 *
 * <p>The panel never touches the problem file. It runs the bundled harness
 * against it, keeps custom cases in {@code .lc-lab/cases/<slug>.json}, and
 * remembers which case the Debug button is pinned to.</p>
 */
public class LabPanel extends JBPanel<LabPanel> implements FileEditorManagerListener, Disposable {

    private static final String[] COLUMNS = {"#", "Case", "Inputs", "Expected", "Result", "Run", "Debug"};
    private static final int RUN_COLUMN = 5;
    private static final int DEBUG_COLUMN = 6;

    private final Project project;
    private final RowModel model = new RowModel();
    private final JBTable table = new JBTable(model) {
        @Override
        public String getToolTipText(MouseEvent event) {
            int row = rowAtPoint(event.getPoint());
            int column = columnAtPoint(event.getPoint());
            if (row < 0 || row >= rows.size()) {
                return null;
            }
            int number = rows.get(row).number();
            if (column == RUN_COLUMN) {
                return "Run case #" + number + " locally (breakpoints ignored)";
            }
            if (column == DEBUG_COLUMN) {
                return "Debug case #" + number + " (stops at your breakpoints)";
            }
            if (column >= 1 && column <= 3) {
                Object value = getValueAt(row, column);
                return value == null ? null : value.toString();
            }
            return super.getToolTipText(event);
        }
    };
    private final JBLabel titleLabel = new JBLabel(" ");
    private final JBLabel subtitleLabel = new JBLabel(" ");
    private final JBLabel targetLabel = new JBLabel(" ");
    private final JBLabel statusLabel = new JBLabel(" ");
    private final JTextArea detail = new JTextArea();
    private final List<Row> rows = new ArrayList<>();
    private final Map<Integer, JSONObject> results = new LinkedHashMap<>();

    private final JButton refreshButton = new JButton("Refresh");
    private final JButton runAllButton = new JButton("Run all", LabIcons.RUN);
    private final JButton addButton = new JButton("Add case");
    private final JButton editButton = new JButton("Edit");
    private final JButton deleteButton = new JButton("Delete");
    private final JButton runCaseButton = new JButton("Run this case", LabIcons.RUN);
    private final JButton debugCaseButton = new JButton("Debug this case", LabIcons.DEBUG);
    private final JButton targetEditButton = new JButton("Edit");
    private final JButton targetUseSelectedButton = new JButton("Use selected");
    private final JButton targetClearButton = new JButton("Clear");

    private LabContext context;
    private JSONObject listReport;
    private Integer armed;
    private boolean busy;
    private String pendingAction;

    public LabPanel(Project project) {
        super(new BorderLayout());
        this.project = project;
        buildUi();
        wireActions();
        FileEditorManager.getInstance(project).addFileEditorManagerListener(this);
        reload();
    }

    @Override
    public void dispose() {
        try {
            if (!project.isDisposed()) {
                FileEditorManager.getInstance(project).removeFileEditorManagerListener(this);
            }
        } catch (Exception ignored) {
            // Project is shutting down; nothing to unregister.
        }
    }

    // ------------------------------------------------------------------
    // UI
    // ------------------------------------------------------------------
    private void buildUi() {
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, titleLabel.getFont().getSize2D() + 3f));
        subtitleLabel.setForeground(JBColor.GRAY);
        statusLabel.setBorder(JBUI.Borders.empty(4, 8));
        detail.setEditable(false);
        detail.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        detail.setBorder(JBUI.Borders.empty(8));

        JPanel header = new JBPanel<>(new BorderLayout());
        header.setBorder(JBUI.Borders.empty(8, 8, 4, 8));

        JPanel titles = new JBPanel<>(new BorderLayout());
        titles.add(titleLabel, BorderLayout.NORTH);
        titles.add(subtitleLabel, BorderLayout.SOUTH);
        header.add(titles, BorderLayout.CENTER);
        header.add(refreshButton, BorderLayout.EAST);

        JPanel targetBar = new JBPanel<>(new BorderLayout());
        Border line = BorderFactory.createLineBorder(JBColor.namedColor("Component.focusColor",
                new JBColor(new Color(0x3D6FB4), new Color(0x5B8FD6))));
        targetBar.setBorder(BorderFactory.createCompoundBorder(line, JBUI.Borders.empty(6, 8)));
        targetBar.setBackground(new JBColor(new Color(0xEEF4FD), new Color(0x2C3748)));
        targetLabel.setForeground(new JBColor(new Color(0x17335C), new Color(0xE7EEF9)));
        targetLabel.setFont(targetLabel.getFont().deriveFont(Font.BOLD));
        targetBar.add(targetLabel, BorderLayout.CENTER);

        JPanel targetButtons = new JBPanel<>(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        targetButtons.setOpaque(false);
        targetEditButton.setToolTipText("Edit the case the debugger is pinned to");
        targetUseSelectedButton.setToolTipText("Pin the selected case for Debug");
        targetClearButton.setToolTipText("Unpin the debug target");
        targetButtons.add(targetEditButton);
        targetButtons.add(targetUseSelectedButton);
        targetButtons.add(targetClearButton);
        targetBar.add(targetButtons, BorderLayout.EAST);

        JPanel north = new JBPanel<>(new BorderLayout());
        north.add(header, BorderLayout.NORTH);
        JPanel barWrap = new JBPanel<>(new BorderLayout());
        barWrap.setBorder(JBUI.Borders.empty(0, 8, 6, 8));
        barWrap.add(targetBar, BorderLayout.CENTER);
        north.add(barWrap, BorderLayout.SOUTH);

        JPanel buttons = new JBPanel<>(new FlowLayout(FlowLayout.LEFT, 4, 4));
        buttons.add(runAllButton);
        buttons.add(addButton);
        buttons.add(editButton);
        buttons.add(deleteButton);

        runAllButton.setToolTipText("Run every example and custom case locally, without submitting");
        addButton.setToolTipText("Add your own test case for this problem");
        editButton.setToolTipText("Edit the selected case (examples are copied into a custom case)");
        deleteButton.setToolTipText("Delete the selected custom case");
        refreshButton.setToolTipText("Reload the cases from this problem and the .lc-lab case file");
        runCaseButton.setToolTipText("Run only the selected case; breakpoints are ignored");
        debugCaseButton.setToolTipText("Debug the selected case and stop at your breakpoints");

        table.setRowHeight(JBUI.scale(24));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(false);
        table.getColumnModel().getColumn(0).setMaxWidth(JBUI.scale(42));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(150));
        table.getColumnModel().getColumn(2).setPreferredWidth(JBUI.scale(210));
        table.getColumnModel().getColumn(3).setPreferredWidth(JBUI.scale(110));
        table.getColumnModel().getColumn(4).setMaxWidth(JBUI.scale(70));
        table.getColumnModel().getColumn(4).setPreferredWidth(JBUI.scale(60));
        table.getColumnModel().getColumn(4).setCellRenderer(new ResultRenderer());
        table.getColumnModel().getColumn(RUN_COLUMN).setMinWidth(JBUI.scale(30));
        table.getColumnModel().getColumn(RUN_COLUMN).setMaxWidth(JBUI.scale(34));
        table.getColumnModel().getColumn(RUN_COLUMN).setPreferredWidth(JBUI.scale(32));
        table.getColumnModel().getColumn(RUN_COLUMN).setCellRenderer(
                new IconRenderer(LabIcons.RUN));
        table.getColumnModel().getColumn(DEBUG_COLUMN).setMinWidth(JBUI.scale(34));
        table.getColumnModel().getColumn(DEBUG_COLUMN).setMaxWidth(JBUI.scale(38));
        table.getColumnModel().getColumn(DEBUG_COLUMN).setPreferredWidth(JBUI.scale(36));
        table.getColumnModel().getColumn(DEBUG_COLUMN).setCellRenderer(
                new IconRenderer(LabIcons.DEBUG));

        // The two action columns are icon-only, so the header carries the icon
        // instead of text that would otherwise be clipped to "...".
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable source, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel label = (JLabel) super.getTableCellRendererComponent(
                        source, value, isSelected, hasFocus, row, column);
                if (column == RUN_COLUMN) {
                    label.setText("");
                    label.setIcon(LabIcons.RUN);
                    label.setHorizontalAlignment(SwingConstants.CENTER);
                    label.setToolTipText("Run this case locally (breakpoints ignored)");
                } else if (column == DEBUG_COLUMN) {
                    label.setText("");
                    label.setIcon(LabIcons.DEBUG);
                    label.setHorizontalAlignment(SwingConstants.CENTER);
                    label.setToolTipText("Debug this case (stops at your breakpoints)");
                } else {
                    label.setIcon(null);
                    label.setHorizontalAlignment(SwingConstants.LEADING);
                    label.setToolTipText(null);
                }
                return label;
            }
        });

        JPanel tablePanel = new JBPanel<>(new BorderLayout());
        tablePanel.add(buttons, BorderLayout.NORTH);
        tablePanel.add(new JBScrollPane(table), BorderLayout.CENTER);

        JPanel detailPanel = new JBPanel<>(new BorderLayout());
        JPanel detailHeader = new JBPanel<>(new BorderLayout());
        JBLabel detailTitle = new JBLabel("Case detail");
        detailTitle.setBorder(JBUI.Borders.empty(4, 8));
        detailTitle.setFont(detailTitle.getFont().deriveFont(Font.BOLD));
        detailHeader.add(detailTitle, BorderLayout.WEST);
        JPanel caseActions = new JBPanel<>(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        caseActions.add(runCaseButton);
        caseActions.add(debugCaseButton);
        detailHeader.add(caseActions, BorderLayout.EAST);
        detailPanel.add(detailHeader, BorderLayout.NORTH);
        detailPanel.add(new JBScrollPane(detail), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tablePanel, detailPanel);
        split.setResizeWeight(0.55);
        split.setContinuousLayout(true);
        split.setBorder(JBUI.Borders.empty());

        add(north, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);

        updateTargetBar();
        updateSelectionButtons();
    }

    private void wireActions() {
        refreshButton.addActionListener(e -> reload());
        runAllButton.addActionListener(e -> run(null, false));
        runCaseButton.addActionListener(e -> run(selectedNumber(), false));
        debugCaseButton.addActionListener(e -> run(selectedNumber(), true));
        addButton.addActionListener(e -> addCase());
        editButton.addActionListener(e -> editSelected());
        deleteButton.addActionListener(e -> deleteSelected());
        targetEditButton.addActionListener(e -> editArmedOrSelected());
        targetUseSelectedButton.addActionListener(e -> {
            Integer number = selectedNumber();
            if (number == null) {
                Messages.showInfoMessage(project, "Select a case first.", "LC Lab");
                return;
            }
            armed = number;
            LabState.setArmed(project, context.filePath, context.slug, armed);
            updateTargetBar();
            updateSelectionButtons();
        });
        targetClearButton.addActionListener(e -> {
            armed = null;
            if (context != null) {
                LabState.setArmed(project, context.filePath, context.slug, null);
            }
            updateTargetBar();
        });

        table.getSelectionModel().addListSelectionListener(this::onSelectionChanged);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int row = table.rowAtPoint(e.getPoint());
                int column = table.columnAtPoint(e.getPoint());
                if (row >= 0 && row < rows.size()) {
                    if (column == RUN_COLUMN) {
                        table.setRowSelectionInterval(row, row);
                        run(rows.get(row).number(), false);
                        return;
                    }
                    if (column == DEBUG_COLUMN) {
                        table.setRowSelectionInterval(row, row);
                        run(rows.get(row).number(), true);
                        return;
                    }
                }
                if (e.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    editSelected();
                }
            }
        });
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("DELETE"), "lc-lab-delete");
        table.getActionMap().put("lc-lab-delete", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                deleteSelected();
            }
        });
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ENTER"), "lc-lab-run");
        table.getActionMap().put("lc-lab-run", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                run(selectedNumber(), false);
            }
        });

        table.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                int column = table.columnAtPoint(e.getPoint());
                table.setCursor(column == RUN_COLUMN || column == DEBUG_COLUMN
                        ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                        : Cursor.getDefaultCursor());
            }
        });

        JPopupMenu menu = new JPopupMenu();
        JMenuItem runItem = new JMenuItem("Run this case", LabIcons.RUN);
        runItem.addActionListener(e -> run(selectedNumber(), false));
        JMenuItem debugItem = new JMenuItem("Debug this case", LabIcons.DEBUG);
        debugItem.addActionListener(e -> run(selectedNumber(), true));
        JMenuItem editItem = new JMenuItem("Edit case");
        editItem.addActionListener(e -> editSelected());
        JMenuItem deleteItem = new JMenuItem("Delete case");
        deleteItem.addActionListener(e -> deleteSelected());
        menu.add(runItem);
        menu.add(debugItem);
        menu.addSeparator();
        menu.add(editItem);
        menu.add(deleteItem);
        table.setComponentPopupMenu(menu);
    }

    private void onSelectionChanged(ListSelectionEvent event) {
        if (event.getValueIsAdjusting()) {
            return;
        }
        updateSelectionButtons();
        updateDetail();
    }

    private void updateSelectionButtons() {
        Row row = selectedRow();
        boolean custom = row != null && "custom".equals(row.summary.getString("source"));
        editButton.setEnabled(!busy && row != null);
        deleteButton.setEnabled(!busy && custom);
        runCaseButton.setEnabled(!busy && row != null);
        debugCaseButton.setEnabled(!busy && row != null);
        targetUseSelectedButton.setEnabled(!busy && row != null);
        boolean hasTarget = armed != null;
        targetEditButton.setEnabled(!busy && hasTarget);
        targetClearButton.setEnabled(!busy && hasTarget);
    }

    // ------------------------------------------------------------------
    // Reload / list
    // ------------------------------------------------------------------
    public void reload() {
        if (busy) {
            return;
        }
        LabContext current = LabContext.current(project);
        if (current == null) {
            context = null;
            rows.clear();
            results.clear();
            model.fireTableDataChanged();
            titleLabel.setText("LC Lab");
            subtitleLabel.setText("Open a LeetCode problem file to run and debug it locally.");
            statusLabel.setText(" ");
            detail.setText("LC Lab runs the problem that is open in the editor.\n\n"
                    + "Open a file created by LeetCode Editor (the ones with the question title in the tab) "
                    + "and this panel will list its examples and your own cases.");
            armed = null;
            listReport = null;
            updateTargetBar();
            updateSelectionButtons();
            setEnabledState(false);
            return;
        }
        context = current;
        titleLabel.setText(current.title);
        subtitleLabel.setText("Loading cases\u2026");
        detail.setText("");
        statusLabel.setText(" ");
        setEnabledState(true);
        busy = true;
        applyBusy(true);
        LabRunner.list(context, (report, error) -> {
            busy = false;
            applyBusy(false);
            applyList(report, error);
        });
    }

    private void applyList(JSONObject report, String error) {
        if (context == null) {
            return;
        }
        if (error != null) {
            listReport = null;
            rows.clear();
            results.clear();
            model.fireTableDataChanged();
            subtitleLabel.setText("Could not read cases");
            statusLabel.setText(" ");
            detail.setText(error);
            updateTargetBar();
            updateSelectionButtons();
            return;
        }
        listReport = report;
        rows.clear();
        JSONArray cases = report == null ? null : report.getJSONArray("cases");
        int examples = 0;
        int customs = 0;
        if (cases != null) {
            for (int i = 0; i < cases.size(); i++) {
                JSONObject summary = cases.getJSONObject(i);
                if (summary == null) {
                    continue;
                }
                rows.add(new Row(summary));
                if ("custom".equals(summary.getString("source"))) {
                    customs++;
                } else {
                    examples++;
                }
            }
        }
        model.fireTableDataChanged();
        subtitleLabel.setText(examples + " example" + (examples == 1 ? "" : "s")
                + " + " + customs + " custom case" + (customs == 1 ? "" : "s")
                + "  \u00b7  " + StringUtils.defaultString(report.getString("signature")));

        Integer stored = LabState.armed(project, context.filePath, context.slug);
        armed = stored != null && numberExists(stored) ? stored : null;
        if (stored != null && armed == null) {
            LabState.setArmed(project, context.filePath, context.slug, null);
        }
        updateTargetBar();
        restoreSelection();
        updateSelectionButtons();
        updateDetail();

        JSONArray warnings = report.getJSONArray("warnings");
        if (warnings != null && !warnings.isEmpty()) {
            statusLabel.setText(warnings.getString(0));
        } else {
            statusLabel.setText(" ");
        }

        String pending = pendingAction;
        pendingAction = null;
        if (pending != null) {
            if ("debug".equals(pending)) {
                run(null, true);
            } else if ("debug-selected".equals(pending)) {
                run(selectedNumber(), true);
            } else if ("selected".equals(pending)) {
                run(selectedNumber(), false);
            } else {
                run(null, false);
            }
        }
    }

    private boolean numberExists(int number) {
        for (Row row : rows) {
            if (row.number() == number) {
                return true;
            }
        }
        return false;
    }

    private void restoreSelection() {
        if (rows.isEmpty()) {
            return;
        }
        int targetRow = 0;
        Integer number = armed != null ? armed : lastSelectedBeforeReload;
        if (number != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).number() == number) {
                    targetRow = i;
                    break;
                }
            }
        }
        table.setRowSelectionInterval(targetRow, targetRow);
    }

    private Integer lastSelectedBeforeReload;

    // ------------------------------------------------------------------
    // Run / debug
    // ------------------------------------------------------------------
    /** Entry point for the editor-toolbar action. */
    public void runAllFromAction() {
        if (context == null) {
            reload();
        }
        if (!busy) {
            run(null, false);
        } else {
            pendingAction = "all";
        }
    }

    /** Entry point for the editor-toolbar action: debug the pinned case. */
    public void debugFromAction() {
        if (!busy) {
            run(null, true);
        } else {
            pendingAction = "debug";
        }
    }

    private void run(Integer caseNumber, boolean debug) {
        if (context == null) {
            return;
        }
        if (busy) {
            pendingAction = debug
                    ? (caseNumber == null ? "debug" : "debug-selected")
                    : (caseNumber == null ? "all" : "selected");
            return;
        }
        if (debug) {
            // An explicit case (the panel's "Debug this case") always wins over
            // the pinned target. The editor action passes null and uses the pin.
            Integer number = caseNumber != null ? caseNumber : armed;
            if (number == null) {
                Messages.showInfoMessage(project,
                        "Pick the case that should go into the debugger:\n"
                                + "select it in the table and press 'Use selected', or press "
                                + "'Debug this case' on a row.",
                        "LC Lab");
                return;
            }
            armQuietly(number);
            try {
                LabDebugger.debug(context, number);
                statusLabel.setText("Debugger started on case #" + number + ". Breakpoints in the file will hit.");
            } catch (Exception e) {
                Messages.showErrorDialog(project, e.getMessage(), "LC Lab debug");
            }
            return;
        }

        busy = true;
        applyBusy(true);
        statusLabel.setText(caseNumber == null ? "Running all cases\u2026" : "Running case #" + caseNumber + "\u2026");
        LabRunner.run(context, caseNumber, (report, error) -> {
            busy = false;
            applyBusy(false);
            applyResults(report, error, caseNumber);
        });
    }

    private void applyResults(JSONObject report, String error, Integer requestedCase) {
        results.clear();
        if (error != null) {
            statusLabel.setText("Run failed");
            detail.setText(error);
            model.fireTableDataChanged();
            updateSelectionButtons();
            return;
        }
        JSONArray cases = report == null ? null : report.getJSONArray("cases");
        if (cases != null) {
            for (int i = 0; i < cases.size(); i++) {
                JSONObject result = cases.getJSONObject(i);
                if (result != null && result.getInteger("number") != null) {
                    results.put(result.getInteger("number"), result);
                }
            }
        }
        model.fireTableDataChanged();

        String topError = report.getString("error");
        int passed = report.getIntValue("passed");
        int checked = report.getIntValue("checked");
        double duration = report.getDoubleValue("durationMs");
        if (topError != null && results.isEmpty()) {
            statusLabel.setText("Run failed");
            detail.setText(topError);
        } else if (requestedCase != null) {
            JSONObject result = results.get(requestedCase);
            boolean ok = result != null && result.getBooleanValue("passed");
            statusLabel.setText(ok ? "Case #" + requestedCase + " passed \u00b7 " + fmt(duration) + " ms"
                    : "Case #" + requestedCase + " failed \u00b7 " + fmt(duration) + " ms");
            if (result != null && result.getString("error") != null) {
                statusLabel.setText("Case #" + requestedCase + " crashed \u00b7 " + fmt(duration) + " ms");
            }
        } else {
            statusLabel.setText(passed + "/" + checked + " passed \u00b7 " + fmt(duration) + " ms");
        }

        int firstFailure = -1;
        for (int i = 0; i < rows.size(); i++) {
            JSONObject result = results.get(rows.get(i).number());
            if (result != null && !result.getBooleanValue("passed")) {
                firstFailure = i;
                break;
            }
        }
        if (firstFailure >= 0) {
            table.setRowSelectionInterval(firstFailure, firstFailure);
        }
        updateSelectionButtons();
        updateDetail();
    }

    private static String fmt(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    // ------------------------------------------------------------------
    // Cases
    // ------------------------------------------------------------------
    private JSONArray paramsDetail() {
        JSONArray detail = listReport == null ? null : listReport.getJSONArray("paramsDetail");
        return detail == null ? new JSONArray() : detail;
    }

    private void addCase() {
        if (context == null) {
            return;
        }
        LabCaseDialog dialog = new LabCaseDialog(project, "New case \u2014 " + context.title, paramsDetail(), null);
        if (!dialog.showAndGet()) {
            return;
        }
        JSONObject created = dialog.getCaseObject();
        if (created == null) {
            return;
        }
        Path file = LabFiles.casesFile(project, context.filePath, context.slug);
        JSONArray cases = LabFiles.readCaseArray(file);
        cases.add(created);
        try {
            LabFiles.writeCaseArray(file, cases);
        } catch (Exception e) {
            Messages.showErrorDialog(project, e.getMessage(), "LC Lab");
            return;
        }
        reload();
    }

    private void editSelected() {
        Row row = selectedRow();
        if (row == null) {
            return;
        }
        editCase(row);
    }

    private void editArmedOrSelected() {
        Row row = armed == null ? null : rowByNumber(armed);
        if (row == null) {
            row = selectedRow();
        }
        if (row != null) {
            editCase(row);
        }
    }

    private void editCase(Row row) {
        if (context == null) {
            return;
        }
        boolean custom = "custom".equals(row.summary.getString("source"));
        Path file = LabFiles.casesFile(project, context.filePath, context.slug);
        JSONArray cases = LabFiles.readCaseArray(file);
        JSONObject initial = null;
        if (custom) {
            Integer index = row.summary.getInteger("customIndex");
            if (index != null && index >= 0 && index < cases.size()) {
                initial = cases.getJSONObject(index);
            }
        } else {
            initial = summaryAsCase(row.summary);
        }
        String title = custom ? "Edit case \u2014 " + context.title
                : "Edit example \u2014 becomes a custom case";
        LabCaseDialog dialog = new LabCaseDialog(project, title, paramsDetail(), initial);
        if (!dialog.showAndGet()) {
            return;
        }
        JSONObject edited = dialog.getCaseObject();
        if (edited == null) {
            return;
        }
        if (custom) {
            Integer index = row.summary.getInteger("customIndex");
            if (index == null || index < 0 || index >= cases.size()) {
                Messages.showErrorDialog(project,
                        "That custom case changed on disk. Press Refresh and try again.", "LC Lab");
                return;
            }
            cases.set(index, edited);
        } else {
            cases.add(edited);
            armed = null;
            LabState.setArmed(project, context.filePath, context.slug, null);
        }
        try {
            LabFiles.writeCaseArray(file, cases);
        } catch (Exception e) {
            Messages.showErrorDialog(project, e.getMessage(), "LC Lab");
            return;
        }
        reload();
    }

    private void deleteSelected() {
        Row row = selectedRow();
        if (row == null || !"custom".equals(row.summary.getString("source")) || context == null) {
            return;
        }
        int answer = Messages.showYesNoDialog(project,
                "Delete \"" + row.summary.getString("label") + "\"?",
                "LC Lab", Messages.getQuestionIcon());
        if (answer != Messages.YES) {
            return;
        }
        Integer index = row.summary.getInteger("customIndex");
        Path file = LabFiles.casesFile(project, context.filePath, context.slug);
        JSONArray cases = LabFiles.readCaseArray(file);
        if (index == null || index < 0 || index >= cases.size()) {
            Messages.showErrorDialog(project,
                    "That custom case changed on disk. Press Refresh and try again.", "LC Lab");
            return;
        }
        int deletedNumber = row.number();
        cases.remove(index);
        try {
            LabFiles.writeCaseArray(file, cases);
        } catch (Exception e) {
            Messages.showErrorDialog(project, e.getMessage(), "LC Lab");
            return;
        }
        if (armed != null && armed >= deletedNumber) {
            armed = null;
            LabState.setArmed(project, context.filePath, context.slug, null);
        }
        reload();
    }

    private JSONObject summaryAsCase(JSONObject summary) {
        JSONObject initial = new JSONObject(true);
        initial.put("name", summary.getString("label"));
        JSONObject inputs = summary.getJSONObject("inputs");
        if (inputs != null && inputs.containsKey("_positional")) {
            initial.put("args", inputs.getJSONArray("_positional"));
        } else {
            initial.put("args", inputs == null ? new JSONObject() : inputs);
        }
        if (summary.getBooleanValue("hasExpected")) {
            initial.put("expected", summary.get("expected"));
        }
        return initial;
    }

    private void armQuietly(int number) {
        armed = number;
        if (context != null) {
            LabState.setArmed(project, context.filePath, context.slug, number);
        }
        updateTargetBar();
        updateSelectionButtons();
    }

    private Row rowByNumber(int number) {
        for (Row row : rows) {
            if (row.number() == number) {
                return row;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------
    private Row selectedRow() {
        int index = table.getSelectedRow();
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    private Integer selectedNumber() {
        Row row = selectedRow();
        if (row != null) {
            lastSelectedBeforeReload = row.number();
            return row.number();
        }
        return null;
    }

    private void updateTargetBar() {
        Row row = armed == null ? null : rowByNumber(armed);
        if (row == null) {
            targetLabel.setText("DEBUG TARGET   none \u2014 select a case and press Debug, or Use selected.");
        } else {
            targetLabel.setText("DEBUG TARGET   #" + row.number() + "  \u00b7  " + row.summary.getString("label")
                    + "  \u00b7  " + abbreviate(LabJson.describeInputs(row.summary.getJSONObject("inputs")), 90));
        }
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max - 1) + "\u2026";
    }

    private void updateDetail() {
        Row row = selectedRow();
        if (row == null) {
            detail.setText("");
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("#").append(row.number()).append("  ").append(row.summary.getString("label"))
                .append("  (").append(row.summary.getString("source")).append(")\n");
        text.append("Inputs:   ").append(LabJson.describeInputs(row.summary.getJSONObject("inputs"))).append('\n');
        if (row.summary.getBooleanValue("hasExpected")) {
            text.append("Expected: ").append(LabJson.display(row.summary.get("expected"))).append('\n');
        } else {
            text.append("Expected: (run only, no expected value)\n");
        }
        JSONObject result = results.get(row.number());
        if (result == null) {
            text.append('\n').append("Not run yet.");
        } else {
            text.append('\n');
            text.append("Result:   ").append(result.getBooleanValue("passed") ? "PASS" : "FAIL")
                    .append("  \u00b7  ").append(fmt(result.getDoubleValue("durationMs"))).append(" ms\n");
            text.append("Got:      ").append(result.getString("gotDisplay")).append('\n');
            String error = result.getString("error");
            if (error != null) {
                text.append('\n').append("Error:\n").append(error).append('\n');
            }
            String stdout = result.getString("stdout");
            if (StringUtils.isNotBlank(stdout)) {
                text.append('\n').append("Printed output:\n").append(stdout).append('\n');
            }
        }
        detail.setText(text.toString());
        detail.setCaretPosition(0);
    }

    private void applyBusy(boolean value) {
        refreshButton.setEnabled(!value);
        runAllButton.setEnabled(!value && context != null);
        runCaseButton.setEnabled(!value && selectedRow() != null);
        debugCaseButton.setEnabled(!value && selectedRow() != null);
        addButton.setEnabled(!value && context != null);
        editButton.setEnabled(!value && selectedRow() != null);
        deleteButton.setEnabled(!value && selectedRow() != null
                && "custom".equals(selectedRow().summary.getString("source")));
        targetEditButton.setEnabled(!value && armed != null);
        targetUseSelectedButton.setEnabled(!value && selectedRow() != null);
        targetClearButton.setEnabled(!value && armed != null);
    }

    private void setEnabledState(boolean enabled) {
        runAllButton.setEnabled(enabled);
        addButton.setEnabled(enabled);
        editButton.setEnabled(enabled);
        deleteButton.setEnabled(enabled);
        runCaseButton.setEnabled(enabled);
        debugCaseButton.setEnabled(enabled);
    }

    @Override
    public void selectionChanged(@NotNull FileEditorManagerEvent event) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (busy) {
                return;
            }
            LabContext current = LabContext.current(project);
            if (current == null) {
                if (context != null) {
                    reload();
                }
                return;
            }
            if (context == null || !context.filePath.equals(current.filePath)) {
                reload();
            }
        });
    }

    private final class Row {
        final JSONObject summary;

        Row(JSONObject summary) {
            this.summary = summary;
        }

        int number() {
            Integer number = summary.getInteger("number");
            return number == null ? 0 : number;
        }
    }

    private final class RowModel extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            Row row = rows.get(rowIndex);
            switch (columnIndex) {
                case 0:
                    return row.number();
                case 1:
                    return row.summary.getString("label");
                case 2:
                    return LabJson.describeInputs(row.summary.getJSONObject("inputs"));
                case 3:
                    return row.summary.getBooleanValue("hasExpected")
                            ? LabJson.display(row.summary.get("expected")) : "\u2014";
                case 4:
                    JSONObject result = results.get(row.number());
                    if (result == null) {
                        return "";
                    }
                    if (result.getString("error") != null) {
                        return "ERROR";
                    }
                    return result.getBooleanValue("passed") ? "PASS" : "FAIL";
                case RUN_COLUMN:
                case DEBUG_COLUMN:
                    return "";
                default:
                    return "";
            }
        }
    }

    /**
     * One icon per action cell. Run and Debug get different icons so a row reads
     * as "play this case" vs "bug this case" without hovering.
     */
    private final class IconRenderer extends DefaultTableCellRenderer {
        private final Icon icon;

        IconRenderer(Icon icon) {
            this.icon = icon;
            setHorizontalAlignment(SwingConstants.CENTER);
            setVerticalAlignment(SwingConstants.CENTER);
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, "", isSelected, false, row, column);
            setIcon(icon);
            setToolTipText(column == RUN_COLUMN
                    ? "Run this case locally (breakpoints ignored)"
                    : "Debug this case (stops at your breakpoints)");
            return this;
        }
    }

    private final class ResultRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            Component component = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            String text = value == null ? "" : value.toString();
            if (!isSelected) {
                if ("PASS".equals(text)) {
                    component.setForeground(new JBColor(new Color(0x1B7F3B), new Color(0x6FCF97)));
                } else if ("FAIL".equals(text) || "ERROR".equals(text)) {
                    component.setForeground(new JBColor(new Color(0xB3261E), new Color(0xFF8A80)));
                } else {
                    component.setForeground(table.getForeground());
                }
            }
            setHorizontalAlignment(SwingConstants.CENTER);
            return component;
        }
    }
}
