/*******************************************************************************
 * Copyright (c) 2018, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.commons.java;

import java.net.URI;

import org.springframework.ide.vscode.commons.jandex.JandexClasspath;
import org.springframework.ide.vscode.commons.jandex.JandexIndex.JavadocProviderFactory;
import org.springframework.ide.vscode.commons.languageserver.java.JavadocService;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.util.FileObserver;

/**
 * Java project with a Jandex index of its classpath. The build of the project is up to the subclass, see
 * {@link #getProjectBuild()}.
 */
public abstract class JavaProject extends AbstractJavaProject {

	private final FileObserver fileObserver;
	private final JavadocProviderFactory javadocProviderFactory;

	public JavaProject(FileObserver fileObserver, URI uri, IClasspath classpath, JavadocService javadocService) {
		super(uri, classpath);
		this.fileObserver = fileObserver;
		this.javadocProviderFactory = (classpathResource) -> {
			CPE cpe = IClasspathUtil.findEntryForBinaryRoot(classpath, classpathResource);
			return javadocService.javadocProvider(uri, cpe);
		};
	}

	@Override
	protected ClasspathIndex createIndex() {
		return new JandexClasspath(getClasspath(), fileObserver, javadocProviderFactory);
	}

}
