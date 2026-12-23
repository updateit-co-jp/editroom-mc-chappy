package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

import jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot;

/** Selects the Project Explorer projects exposed to a Codex thread. */
final class ProjectScopeDialog extends TitleAreaDialog {
    private final List<ProjectRoot> projects;
    private final Set<String> initialSelection;
    private final boolean initiallyAll;
    private Button allProjects;
    private Table table;
    private List<String> selectedProjectNames = List.of();

    ProjectScopeDialog(Shell parentShell, List<ProjectRoot> projects, List<String> configuredNames) {
        super(parentShell);
        this.projects = projects == null ? List.of() : List.copyOf(projects);
        this.initialSelection = new HashSet<>(configuredNames == null ? List.of() : configuredNames);
        this.initiallyAll = this.initialSelection.isEmpty();
    }

    @Override
    public void create() {
        super.create();
        setTitle(UiMessages.text("projectScope.title"));
        setMessage(UiMessages.text("projectScope.message"));
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite root = (Composite) super.createDialogArea(parent);
        Composite body = new Composite(root, SWT.NONE);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        body.setLayout(new GridLayout(1, false));

        allProjects = new Button(body, SWT.CHECK);
        allProjects.setText(UiMessages.text("projectScope.all"));
        allProjects.setSelection(initiallyAll);
        allProjects.addListener(SWT.Selection, event -> updateEnablement());

        table = new Table(body, SWT.BORDER | SWT.CHECK | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        GridData tableData = new GridData(SWT.FILL, SWT.FILL, true, true);
        tableData.widthHint = 620;
        tableData.heightHint = 300;
        table.setLayoutData(tableData);
        TableColumn projectColumn = new TableColumn(table, SWT.LEFT);
        projectColumn.setText(UiMessages.text("projectScope.project"));
        projectColumn.setWidth(220);
        TableColumn locationColumn = new TableColumn(table, SWT.LEFT);
        locationColumn.setText(UiMessages.text("projectScope.location"));
        locationColumn.setWidth(390);
        for (ProjectRoot project : projects) {
            TableItem item = new TableItem(table, SWT.NONE);
            item.setText(new String[] { project.name(), project.path().toString() });
            item.setData(project.name());
            item.setChecked(initiallyAll || initialSelection.contains(project.name()));
        }

        Composite actions = new Composite(body, SWT.NONE);
        actions.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        actions.setLayout(new GridLayout(2, false));
        Button selectAll = new Button(actions, SWT.PUSH);
        selectAll.setText(UiMessages.text("projectScope.selectAll"));
        selectAll.addListener(SWT.Selection, event -> setChecked(true));
        Button clear = new Button(actions, SWT.PUSH);
        clear.setText(UiMessages.text("projectScope.clear"));
        clear.addListener(SWT.Selection, event -> setChecked(false));
        updateEnablement();
        return root;
    }

    List<String> selectedProjectNames() {
        return selectedProjectNames;
    }

    @Override
    protected void okPressed() {
        if (allProjects.getSelection()) {
            selectedProjectNames = List.of();
            super.okPressed();
            return;
        }
        ArrayList<String> selected = new ArrayList<>();
        for (TableItem item : table.getItems()) {
            if (item.getChecked()) {
                selected.add(String.valueOf(item.getData()));
            }
        }
        if (selected.isEmpty()) {
            MessageDialog.openWarning(getShell(), UiMessages.text("projectScope.none.title"),
                    UiMessages.text("projectScope.none.message"));
            return;
        }
        selectedProjectNames = selected.stream().distinct().sorted().toList();
        super.okPressed();
    }

    private void setChecked(boolean checked) {
        for (TableItem item : table.getItems()) {
            item.setChecked(checked);
        }
    }

    private void updateEnablement() {
        if (table != null && !table.isDisposed()) {
            table.setEnabled(!allProjects.getSelection());
        }
    }
}
