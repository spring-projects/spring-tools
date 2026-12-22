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
package org.springframework.ide.vscode.boot.java.value;

import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.lsp4j.Location;
import org.springframework.ide.vscode.boot.java.beans.CachedIndexElement;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.utils.ASTUtils;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaContext;
import org.springframework.ide.vscode.commons.util.text.IRegion;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

/**
 * Creates an index element for every property key an annotation refers to, wherever the annotation
 * is - not only on beans.
 *
 * @author Martin Lippert
 */
public class PropertyReferenceIndexer implements SpringComponentIndexer {

	@Override
	public void index(Annotation annotation, SpringIndexerJavaContext context) throws Exception {
		if (!PropertyReference.isSupported(annotation)) {
			return;
		}

		addDependenciesToConstants(annotation, context);

		TextDocument doc = context.getDoc();
		for (PropertyReference reference : PropertyReference.findAll(annotation)) {
			IRegion region = reference.region();
			Location location = new Location(doc.getUri(), doc.toRange(region.getOffset(), region.getLength()));
			context.getGeneratedIndexElements().add(new CachedIndexElement(context.getDocURI(),
					new PropertyReferenceIndexElement(reference.key(), location)));
		}
	}

	/**
	 * The keys can come from constants of other types, index the file again when those change.
	 */
	private void addDependenciesToConstants(Annotation annotation, SpringIndexerJavaContext context) {
		annotation.accept(new ASTVisitor() {
			@Override
			public boolean visit(SimpleName node) {
				ASTUtils.collectTypeDependenciesForConstantExpression(node, context::addDependency);
				return false;
			}

			@Override
			public boolean visit(QualifiedName node) {
				ASTUtils.collectTypeDependenciesForConstantExpression(node, context::addDependency);
				return false;
			}
		});
	}

}
