/*******************************************************************************
 * Copyright (c) 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.tooling.boot.ls.prefs;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.preference.FieldEditor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

/**
 * A field editor for a multi-line text, stored as is in the preference (lines separated by newlines).
 *
 * @author Martin Lippert
 */
public class MultiLineTextFieldEditor extends FieldEditor {

	private static final int HEIGHT_IN_LINES = 6;

	private Text text;

	public MultiLineTextFieldEditor(String name, String labelText, Composite parent) {
		init(name, labelText);
		createControl(parent);
	}

	@Override
	protected void adjustForNumColumns(int numColumns) {
		((GridData) getLabelControl().getLayoutData()).horizontalSpan = numColumns;
		((GridData) text.getLayoutData()).horizontalSpan = numColumns;
	}

	@Override
	protected void doFillIntoGrid(Composite parent, int numColumns) {
		Label label = getLabelControl(parent);
		GridDataFactory.fillDefaults().span(numColumns, 1).applyTo(label);

		text = new Text(parent, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
		GridDataFactory.fillDefaults().span(numColumns, 1).grab(true, false)
				.hint(SWT.DEFAULT, text.getLineHeight() * HEIGHT_IN_LINES).applyTo(text);
		text.addModifyListener(e -> valueChanged());
	}

	private void valueChanged() {
		setPresentsDefaultValue(false);
		fireValueChanged(VALUE, "", text.getText());
	}

	@Override
	protected void doLoad() {
		if (text != null) {
			text.setText(getPreferenceStore().getString(getPreferenceName()));
		}
	}

	@Override
	protected void doLoadDefault() {
		if (text != null) {
			text.setText(getPreferenceStore().getDefaultString(getPreferenceName()));
		}
		valueChanged();
	}

	@Override
	protected void doStore() {
		getPreferenceStore().setValue(getPreferenceName(), text.getText());
	}

	@Override
	public int getNumberOfControls() {
		return 1;
	}

	@Override
	public void setFocus() {
		if (text != null) {
			text.setFocus();
		}
	}

}
