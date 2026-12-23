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
package org.springframework.ide.vscode.boot.java.utils;

import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IProblemCollector;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IReconcileEngine;
import org.springframework.ide.vscode.commons.util.text.IDocument;

/**
 * Leaves the documents in {@link ExcludedSourcePaths excluded paths} alone: they are not validated
 * (and their earlier problems are cleared), all the other documents go to the wrapped engine.
 *
 * @author Martin Lippert
 */
public class ExcludingReconcileEngine implements IReconcileEngine {

	private final IReconcileEngine delegate;
	private final JavaProjectFinder projectFinder;
	private final Supplier<ExcludedSourcePaths> excludedPaths;

	public ExcludingReconcileEngine(IReconcileEngine delegate, JavaProjectFinder projectFinder, Supplier<ExcludedSourcePaths> excludedPaths) {
		this.delegate = delegate;
		this.projectFinder = projectFinder;
		this.excludedPaths = excludedPaths;
	}

	@Override
	public void reconcile(IDocument doc, IProblemCollector problemCollector) {
		if (isExcluded(doc)) {
			IReconcileEngine.NULL.reconcile(doc, problemCollector);
		}
		else {
			delegate.reconcile(doc, problemCollector);
		}
	}

	private boolean isExcluded(IDocument doc) {
		String uri = doc.getUri();
		ExcludedSourcePaths excluded = excludedPaths.get();
		if (uri == null || excluded.isEmpty()) {
			return false;
		}
		Optional<IJavaProject> project = projectFinder.find(new TextDocumentIdentifier(uri));
		return project.isPresent() && excluded.matches(project.get(), uri);
	}

}
