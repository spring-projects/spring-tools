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
package org.springframework.ide.vscode.boot.java.utils;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.reconcilers.ReconcilingIndex;
import org.springframework.ide.vscode.boot.java.reconcilers.RequiredCompleteAstException;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeClassElement;

/**
 * Walks compilation unit ASTs to collect Spring index symbols and optionally run reconciliation.
 *
 * @author Martin Lippert
 */
public class SpringIndexerJavaAstScanner {

	private static final Logger log = LoggerFactory.getLogger(SpringIndexerJavaAstScanner.class);

	private final SpringComponentIndexer[] componentIndexers;
	private final SpringIndexerJavaDependencyTracker dependencyTracker;
	private final BiConsumer<SpringIndexerJavaContext, ReconcilingIndex> reconcileAction;
	private final BooleanSupplier excludeGeneratedTypes;

	/**
	 * @param excludeGeneratedTypes whether types marked as generated (see {@link ASTUtils#isGenerated})
	 *        are left out of the index
	 */
	public SpringIndexerJavaAstScanner(SpringComponentIndexer[] componentIndexers,
			SpringIndexerJavaDependencyTracker dependencyTracker,
			BiConsumer<SpringIndexerJavaContext, ReconcilingIndex> reconcileAction,
			BooleanSupplier excludeGeneratedTypes) {
		this.componentIndexers = componentIndexers;
		this.dependencyTracker = dependencyTracker;
		this.reconcileAction = reconcileAction;
		this.excludeGeneratedTypes = excludeGeneratedTypes;
	}

	public void scanAST(SpringIndexerJavaContext context, boolean includeReconcile, ReconcilingIndex reconcilingIndex) {
		scanAST(context, includeReconcile, reconcilingIndex, true);
	}

	/**
	 * @param updateDependencyTracking when false, skips updating {@link SpringIndexerJavaDependencyTracker}
	 *        (e.g. ad-hoc document symbols from editor buffers must not overwrite disk-indexed dependencies).
	 */
	public void scanAST(SpringIndexerJavaContext context, boolean includeReconcile, ReconcilingIndex reconcilingIndex,
			boolean updateDependencyTracking) {
		boolean excludeGenerated = excludeGeneratedTypes.getAsBoolean();

		try {
			context.getCu().accept(new ASTVisitor() {

				@Override
				public boolean preVisit2(ASTNode node) {
					if (excludeGenerated && node instanceof AbstractTypeDeclaration type && ASTUtils.isGenerated(type)) {
						// nothing inside of the type gets indexed, but it still counts as scanned, so that
						// the files depending on it get re-scanned when it gets re-generated
						context.addScannedType(type.resolveBinding());
						return false;
					}
					return true;
				}

				@Override
				public boolean visit(PackageDeclaration node) {
					extractSafely(context, node::toString, () -> extractSymbolInformation(node, context));
					return super.visit(node);
				}

				@Override
				public boolean visit(TypeDeclaration node) {
					extractSafely(context, node::toString, () -> {
						context.addScannedType(node.resolveBinding());
						extractSymbolInformation(node, context);
					});
					return super.visit(node);
				}

				@Override
				public boolean visit(RecordDeclaration node) {
					extractSafely(context, node::toString, () -> {
						context.addScannedType(node.resolveBinding());
						extractSymbolInformation(node, context);
					});
					return super.visit(node);
				}

				@Override
				public boolean visit(AnnotationTypeDeclaration node) {
					extractSafely(context, node::toString, () -> {
						context.addScannedType(node.resolveBinding());
						extractSymbolInformation(node, context);
					});
					return super.visit(node);
				}

				@Override
				public boolean visit(MethodDeclaration node) {
					extractSafely(context, node::toString, () -> extractSymbolInformation(node, context));
					return super.visit(node);
				}

				@Override
				public boolean visit(SingleMemberAnnotation node) {
					extractSafely(context, node::toString, () -> extractSymbolInformation(node, context));
					return super.visit(node);
				}

				@Override
				public boolean visit(NormalAnnotation node) {
					extractSafely(context, node::toString, () -> extractSymbolInformation(node, context));
					return super.visit(node);
				}
			});
		}
		catch (RequiredCompleteAstException e) {
			if (!context.isFullAst()) {
				context.getNextPassFiles().add(context.getFile());
				context.resetDocumentRelatedElements(context.getDocURI());
			}
			else {
				log.error("Complete AST required but it is complete already. Analyzing ", context.getDocURI());
			}
		}

		// every indexer has run for this file by now, so it is finally known which members got an
		// element (and therefore a node) of their own - which is what a type's content hash has to
		// leave out, so that editing a member lights up that member rather than its type
		hashScannedTypes(context);

		if (includeReconcile) {
			reconcileAction.accept(context, reconcilingIndex);
		}

		if (updateDependencyTracking) {
			dependencyTracker.update(context.getProject(), SourceJavaFile.of(context.getFile()), context.getDependencies());
		}
	}

	private void hashScannedTypes(SpringIndexerJavaContext context) {
		if (context.getTypesToHash().isEmpty()) {
			return;
		}

		for (Map.Entry<AbstractTypeDeclaration, StereotypeClassElement> type : context.getTypesToHash().entrySet()) {
			try {
				// everything with a node of its own is left out - except this type itself, which is
				// marked as well so that the types around it leave it out
				List<ASTNode> excluded = context.getNodesWithOwnIndexElement().stream()
						.filter(node -> node != type.getKey())
						.toList();

				type.getValue().setContentHash(ASTUtils.contentHash(context.getDoc(), type.getKey(), excluded));
			}
			catch (Exception e) {
				log.error("error computing the content hash of a type in '{}'", context.getDocURI(), e);
			}
		}
	}

	/**
	 * @param nodeDescription the source of the node, for the log - only asked for when logging an
	 *        error, since printing a type declaration prints the entire type
	 */
	private void extractSafely(SpringIndexerJavaContext context, Supplier<String> nodeDescription, SymbolExtraction extraction)
			throws RequiredCompleteAstException {
		try {
			extraction.run();
		}
		catch (RequiredCompleteAstException e) {
			throw e;
		}
		catch (Exception e) {
			log.error("error extracting symbol information in project '{}' - for docURI '{}' - on node: {}",
					context.getProject().getElementName(), context.getDocURI(), nodeDescription.get(), e);
		}
	}

	private void extractSymbolInformation(TypeDeclaration typeDeclaration, SpringIndexerJavaContext context) throws Exception {
		for (SpringComponentIndexer indexer : componentIndexers) {
			indexer.index(typeDeclaration, context);
		}
	}

	private void extractSymbolInformation(RecordDeclaration recordDeclaration, SpringIndexerJavaContext context) throws Exception {
		for (SpringComponentIndexer indexer : componentIndexers) {
			indexer.index(recordDeclaration, context);
		}
	}

	private void extractSymbolInformation(AnnotationTypeDeclaration annotationTypeDeclaration, SpringIndexerJavaContext context) throws Exception {
		for (SpringComponentIndexer indexer : componentIndexers) {
			indexer.index(annotationTypeDeclaration, context);
		}
	}

	private void extractSymbolInformation(MethodDeclaration methodDeclaration, SpringIndexerJavaContext context) throws Exception {
		for (SpringComponentIndexer indexer : componentIndexers) {
			indexer.index(methodDeclaration, context);
		}
	}

	private void extractSymbolInformation(Annotation annotation, SpringIndexerJavaContext context) throws Exception {
		for (SpringComponentIndexer indexer : componentIndexers) {
			indexer.index(annotation, context);
		}
	}

	private void extractSymbolInformation(PackageDeclaration packageDeclaration, SpringIndexerJavaContext context) throws Exception {
		for (SpringComponentIndexer indexer : componentIndexers) {
			indexer.index(packageDeclaration, context);
		}
	}

	@FunctionalInterface
	private interface SymbolExtraction {
		void run() throws Exception;
	}

}
