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
package org.springframework.ide.vscode.boot.java.utils.test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.utils.ExcludedSourcePaths;
import org.springframework.ide.vscode.boot.java.utils.ExcludingReconcileEngine;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IProblemCollector;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IReconcileEngine;
import org.springframework.ide.vscode.commons.util.text.IDocument;

/**
 * @author Martin Lippert
 */
public class ExcludingReconcileEngineTest {

	private final IReconcileEngine delegate = mock(IReconcileEngine.class);
	private final IProblemCollector collector = mock(IProblemCollector.class);
	private final IJavaProject project = mock(IJavaProject.class);
	private final JavaProjectFinder finder = mock(JavaProjectFinder.class);

	private IDocument doc(String uri) {
		IDocument doc = mock(IDocument.class);
		when(doc.getUri()).thenReturn(uri);
		return doc;
	}

	private ExcludingReconcileEngine engine(ExcludedSourcePaths paths) {
		when(project.getLocationUri()).thenReturn(URI.create("file:///workspace/"));
		when(finder.find(any())).thenReturn(Optional.of(project));
		return new ExcludingReconcileEngine(delegate, finder, () -> paths);
	}

	@Test
	void reconcilesDocumentsThatAreNotExcluded() {
		IDocument doc = doc("file:///workspace/src/main/resources/application.properties");
		engine(ExcludedSourcePaths.DEFAULT).reconcile(doc, collector);
		verify(delegate).reconcile(doc, collector);
	}

	@Test
	void skipsExcludedDocumentsAndClearsTheirProblems() {
		IDocument doc = doc("file:///workspace/target/classes/application.properties");
		engine(ExcludedSourcePaths.DEFAULT).reconcile(doc, collector);

		verify(delegate, never()).reconcile(any(), any());
		verify(collector).beginCollecting();
		verify(collector).endCollecting();
	}

	@Test
	void reconcilesEverythingWithoutPatterns() {
		IDocument doc = doc("file:///workspace/target/classes/application.properties");
		engine(ExcludedSourcePaths.NONE).reconcile(doc, collector);
		verify(delegate).reconcile(doc, collector);
	}

}
