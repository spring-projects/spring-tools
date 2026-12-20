/*******************************************************************************
 * Copyright (c) 2025, 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.commons.protocol.spring;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ProjectElement implements SpringIndexElement {

	private String projectName;

	private Map<String, DocumentElement> documents;
	private List<SpringIndexElement> otherElements;

	private transient volatile List<Bean> cachedBeans;

	public ProjectElement(String projectName) {
		this.projectName = projectName;
		this.documents = new ConcurrentHashMap<>();
		this.otherElements = new ArrayList<>();
	}

	public String getProjectName() {
		return projectName;
	}

	public void removeDocument(String docURI) {
		this.documents.remove(docURI);
		this.cachedBeans = null;
	}

	public DocumentElement getDocument(String docURI) {
		return this.documents.get(docURI);
	}

	/**
	 * Flat list of all {@link Bean} nodes anywhere in this project's element tree,
	 * lazily computed and cached until the project's children change again.
	 */
	public List<Bean> getBeans() {
		List<Bean> beans = this.cachedBeans;
		if (beans == null) {
			beans = Collections.unmodifiableList(SpringIndexElementUtils.getNodesOfType(Bean.class, getChildren()));
			this.cachedBeans = beans;
		}
		return beans;
	}

	@Override
	public List<SpringIndexElement> getChildren() {
		List<SpringIndexElement> result = new ArrayList<>();

		result.addAll(documents.values());
		result.addAll(otherElements);

		return result;
	}

	@Override
	public void addChild(SpringIndexElement child) {
		if (child instanceof DocumentElement document) {
			documents.put(document.getDocURI(), document);
		}
		else {
			// like for a project read from the index cache, which shares one empty list among all elements without children
			if (otherElements == AbstractSpringIndexElement.NO_CHILDREN) {
				otherElements = new ArrayList<>();
			}
			otherElements.add(child);
		}
		this.cachedBeans = null;
	}

	@Override
	public void removeChild(SpringIndexElement doc) {
		if (doc instanceof DocumentElement document) {
			documents.remove(document.getDocURI());
		}
		else if (otherElements != AbstractSpringIndexElement.NO_CHILDREN) {
			otherElements.remove(doc);
		}
		this.cachedBeans = null;
	}

}
