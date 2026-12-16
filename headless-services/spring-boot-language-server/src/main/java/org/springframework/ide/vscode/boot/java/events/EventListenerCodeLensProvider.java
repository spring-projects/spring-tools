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
package org.springframework.ide.vscode.boot.java.events;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ShowDocumentParams;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.springframework.ide.vscode.boot.app.BootJavaConfig;
import org.springframework.ide.vscode.boot.app.BootLanguageServerInitializer;
import org.springframework.ide.vscode.boot.app.FeatureFlag;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.java.commands.EventListenerLookup;
import org.springframework.ide.vscode.boot.java.commands.StructureEventListener;
import org.springframework.ide.vscode.boot.java.handlers.CodeLensProvider;
import org.springframework.ide.vscode.boot.java.handlers.IndexUpdateCodeLensRefresh;
import org.springframework.ide.vscode.boot.java.utils.ASTUtils;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.util.BadLocationException;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

/**
 * Code lenses above the types of events, one for each listener that receives them - the same
 * listeners the structure view shows below the type: those listening on the type itself or on one
 * of its supertypes. Labelled like the structure view labels them, prefixed with a telephone
 * receiver emoji, and with the declaring type by its simple name. A click on the code lens navigates to the
 * listener method.
 *
 * <p>The listeners are those the Spring index found in the project of the event type.
 *
 * @author Martin Lippert
 */
public class EventListenerCodeLensProvider implements CodeLensProvider {

	/**
	 * The prefix of the code lens titles - the "telephone receiver" emoji (U+1F4DE) for an incoming call.
	 */
	static final String TITLE_PREFIX = "\uD83D\uDCDE ";

	private final JavaProjectFinder projectFinder;
	private final SpringMetamodelIndex springIndex;
	private final BootJavaConfig config;

	/**
	 * The listeners of an event are typically declared in other files than the event type, which the
	 * Spring index gets updated for asynchronously - so the code lenses get refreshed after index
	 * updates for the open event types to pick up the added, changed, or removed listeners.
	 */
	public EventListenerCodeLensProvider(JavaProjectFinder projectFinder, SpringMetamodelIndex springIndex, BootJavaConfig config,
			IndexUpdateCodeLensRefresh codeLensRefresh) {
		this.projectFinder = projectFinder;
		this.springIndex = springIndex;
		this.config = config;

		codeLensRefresh.refreshWhen(() -> config.isFeatureEnabled(FeatureFlag.EVENT_LISTENER_CODE_LENS) && config.isEnabledCodeLensForEventListeners());
	}

	@Override
	public void provideCodeLenses(CancelChecker cancelToken, TextDocument document, CompilationUnit cu, List<CodeLens> codeLenses) {
		if (!config.isEnabledCodeLensForEventListeners()) {
			return;
		}

		Optional<IJavaProject> project = projectFinder.find(document.getId());
		if (project.isEmpty()) {
			return;
		}

		List<EventListenerIndexElement> listeners = springIndex.getNodesOfType(project.get().getElementName(), EventListenerIndexElement.class);
		if (listeners.isEmpty()) {
			return;
		}

		EventListenerLookup lookup = new EventListenerLookup(listeners, element -> StructureEventListener.of(element, element.getLocation(), null));

		cu.accept(new ASTVisitor() {

			@Override
			public boolean visit(TypeDeclaration node) {
				provideCodeLenses(cancelToken, node, document, lookup, codeLenses);
				return super.visit(node);
			}

			@Override
			public boolean visit(RecordDeclaration node) {
				provideCodeLenses(cancelToken, node, document, lookup, codeLenses);
				return super.visit(node);
			}

			@Override
			public boolean visit(EnumDeclaration node) {
				provideCodeLenses(cancelToken, node, document, lookup, codeLenses);
				return super.visit(node);
			}

		});
	}

	private void provideCodeLenses(CancelChecker cancelToken, AbstractTypeDeclaration node, TextDocument doc, EventListenerLookup lookup, List<CodeLens> codeLenses) {
		cancelToken.checkCanceled();

		ITypeBinding binding = node.resolveBinding();
		if (binding == null) {
			return;
		}

		// the type and its supertypes named the way the index names those of its types - see StereotypesIndexer
		List<StructureEventListener> listeners = lookup.listenersOf(binding.getBinaryName(), ASTUtils.findSupertypes(binding));
		if (listeners.isEmpty()) {
			return;
		}

		Range range = codeLensRange(node, doc);
		if (range == null) {
			return;
		}

		listeners.stream()
			.filter(listener -> listener.location() != null)
			.map(listener -> createCodeLens(listener, range))
			.sorted(Comparator.comparing(codeLens -> codeLens.getCommand().getTitle()))
			.forEach(codeLenses::add);
	}

	private CodeLens createCodeLens(StructureEventListener listener, Range range) {
		Location target = listener.location();

		ShowDocumentParams showDocParams = new ShowDocumentParams(target.getUri());
		showDocParams.setSelection(target.getRange());

		Command command = new Command();
		command.setTitle(TITLE_PREFIX + listener.label(StructureEventListener::simpleName));
		command.setCommand(BootLanguageServerInitializer.CMD_SHOW_DOC);
		command.setArguments(List.of(showDocParams));

		return new CodeLens(range, command, null);
	}

	/**
	 * From the first annotation or modifier of the type (not its Javadoc) to the end of its name - so
	 * that the code lenses show up above the annotations of the type.
	 */
	private Range codeLensRange(AbstractTypeDeclaration node, TextDocument doc) {
		SimpleName name = node.getName();
		if (name == null) {
			return null;
		}

		try {
			return new Range(doc.toPosition(ASTUtils.bodyDeclarationAnchorOffset(node)),
					doc.toPosition(name.getStartPosition() + name.getLength()));
		}
		catch (BadLocationException e) {
			return null;
		}
	}

}
