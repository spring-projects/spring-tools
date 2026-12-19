/*******************************************************************************
 * Copyright (c) 2026 Broadcom, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.tooling.boot.ls.prefs;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.springframework.tooling.boot.ls.BootLanguageServerPlugin;
import org.springframework.tooling.boot.ls.Constants;

/**
 * Preference page for the settings of the Logical Structure view
 *
 * @author Martin Lippert
 */
public class StructureViewPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

	@Override
	public void init(IWorkbench workbench) {
		setPreferenceStore(BootLanguageServerPlugin.getDefault().getPreferenceStore());
	}

	@Override
	protected void createFieldEditors() {
		Composite fieldEditorParent = getFieldEditorParent();

		addField(new BooleanFieldEditor(Constants.PREF_STRUCTURE_PACKAGE_NODES, "Show package nodes in projects with types in more than one top-level package", fieldEditorParent));
		addField(new BooleanFieldEditor(Constants.PREF_STRUCTURE_SHOW_NON_SPRING_PROJECTS, "Show non-Spring projects", fieldEditorParent));
		addField(new BooleanFieldEditor(Constants.PREF_STRUCTURE_GIT_BASELINE_ENABLED, "Automatically capture a baseline at every git commit to highlight changes against", fieldEditorParent));
		addField(new BooleanFieldEditor(Constants.PREF_STRUCTURE_GIT_BASELINE_PROMPT, "Ask whether to turn on the automatic git baseline when changes are shown", fieldEditorParent));

		// in a composite of its own, as the editor takes two columns, which would turn the whole page into two columns
		Composite historySizeParent = new Composite(fieldEditorParent, SWT.NONE);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(historySizeParent);
		IntegerFieldEditor baselineHistorySize = new IntegerFieldEditor(Constants.PREF_STRUCTURE_BASELINE_HISTORY_SIZE, "Past commit snapshots to retain per project", historySizeParent, 3);
		baselineHistorySize.setValidRange(1, 100);
		addField(baselineHistorySize);
	}

}
