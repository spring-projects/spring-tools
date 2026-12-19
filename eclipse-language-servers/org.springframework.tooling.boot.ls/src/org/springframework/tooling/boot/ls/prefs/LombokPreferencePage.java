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

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.springframework.tooling.boot.ls.BootLanguageServerPlugin;
import org.springframework.tooling.boot.ls.Constants;

/**
 * Preference page for the Lombok support while indexing
 *
 * @author Martin Lippert
 */
public class LombokPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

	@Override
	public void init(IWorkbench workbench) {
		setPreferenceStore(BootLanguageServerPlugin.getDefault().getPreferenceStore());
	}

	@Override
	protected void createFieldEditors() {
		Composite fieldEditorParent = getFieldEditorParent();

		addField(new BooleanFieldEditor(Constants.PREF_LOMBOK, "Take the constructors Lombok generates into account when indexing", fieldEditorParent));
		addField(new BooleanFieldEditor(Constants.PREF_LOMBOK_FIELD_DEFAULTS_FINAL, "All fields final unless @NonFinal (lombok.fieldDefaults.defaultFinal)", fieldEditorParent));
		addField(new BooleanFieldEditor(Constants.PREF_LOMBOK_COPY_SPRING_ANNOTATIONS, "Copy @Qualifier and @Value onto generated constructor parameters (lombok.copyableAnnotations)", fieldEditorParent));
	}

}
