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
package org.springframework.ide.vscode.boot.java.events.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ShowDocumentParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.ide.vscode.boot.app.BootLanguageServerInitializer;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.bootiful.BootLanguageServerTest;
import org.springframework.ide.vscode.boot.bootiful.IndexerTestConf;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.util.text.LanguageId;
import org.springframework.ide.vscode.languageserver.testharness.Editor;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * GH-2109: code lenses above the types of events, one for each listener receiving them - on the
 * type itself or on one of its supertypes - that navigate to the listener method. The same
 * listeners {@code StructureViewEventListenersTest} finds below the types in the structure view.
 *
 * @author Martin Lippert
 */
@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class EventListenerCodeLensProviderTest {

	private static final String SETTING = "codelens-event-listeners-on-events";

	/**
	 * The prefix of the code lens titles: the "telephone receiver" emoji for an incoming call.
	 */
	private static final String INCOMING_CALL = "\uD83D\uDCDE ";

	@Autowired private BootLanguageServerHarness harness;
	@Autowired private JavaProjectFinder projectFinder;
	@Autowired private SpringSymbolIndex indexer;

	private File eventsProject;
	private File variantsProject;

	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);

		eventsProject = new File(ProjectsHarness.class.getResource("/test-projects/test-events-indexing/").toURI());
		variantsProject = new File(ProjectsHarness.class.getResource("/test-projects/test-events-listener-variants/").toURI());

		projectFinder.find(new TextDocumentIdentifier(eventsProject.toURI().toString())).get();
		projectFinder.find(new TextDocumentIdentifier(variantsProject.toURI().toString())).get();

		harness.changeConfiguration(Map.of("boot-java", Map.of("java", Map.of(SETTING, true))));

		// a configuration change re-indexes the projects, wait for it before asserting
		indexer.waitOperation().get(15, TimeUnit.SECONDS);
	}

	@Test
	void listenerOfAPlainEventClassNavigatesToTheListenerMethod() throws Exception {
		Editor editor = open(eventsProject, "src/main/java/com/example/events/demo/CustomEvent.java");

		List<? extends CodeLens> codeLenses = editor.getCodeLenses("CustomEvent", 1);
		assertEquals(List.of(INCOMING_CALL + "CustomEventListener.handleEvent(CustomEvent)"), titles(codeLenses));

		Command command = codeLenses.get(0).getCommand();
		assertEquals(BootLanguageServerInitializer.CMD_SHOW_DOC, command.getCommand());
		assertEquals(1, command.getArguments().size());

		ShowDocumentParams target = assertInstanceOf(ShowDocumentParams.class, command.getArguments().get(0));
		assertTrue(target.getUri().endsWith("/CustomEventListener.java"), target.getUri());
		assertEquals(9, target.getSelection().getStart().getLine());
	}

	/**
	 * Starting at the first annotation of the type, not at its Javadoc - for the code lenses to show
	 * up between the two.
	 */
	@Test
	void codeLensesSitAboveTheAnnotationsOfTheType() throws Exception {
		Editor editor = harness.newEditor(LanguageId.JAVA, """
				package com.example.events.demo;

				/**
				 * An event.
				 */
				@Deprecated
				public class CustomEvent {
				}
				""", eventsProject.toPath().resolve("src/main/java/com/example/events/demo/CustomEvent.java").toUri().toASCIIString());

		List<? extends CodeLens> codeLenses = editor.getCodeLenses("CustomEvent", 1);
		assertEquals(1, codeLenses.size());
		assertEquals(new Position(5, 0), codeLenses.get(0).getRange().getStart());
	}

	@Test
	void listenerOnASupertypeIsShownAboveTheSubtypeToo() throws Exception {
		Editor editor = open(eventsProject, "src/main/java/com/example/events/demo/SpecializedCustomEvent.java");

		assertEquals(List.of(INCOMING_CALL + "CustomEventListener.handleEvent(CustomEvent)"),
				titles(editor.getCodeLenses("SpecializedCustomEvent", 1)));
	}

	/**
	 * Listeners by annotation and by interface, on the event itself and on its supertype
	 * {@code ApplicationEvent}, ordered by label - as in the structure view.
	 */
	@Test
	void listenersOfAnApplicationEventSubclass() throws Exception {
		Editor editor = open(eventsProject, "src/main/java/com/example/events/demo/CustomApplicationEvent.java");

		assertEquals(List.of(
				INCOMING_CALL + "EventListenerPerAnnotation.handleEvent(ApplicationEvent)",
				INCOMING_CALL + "EventListenerPerInterface.onApplicationEvent(ApplicationEvent)",
				INCOMING_CALL + "EventListenerPerInterfaceAndBeanMethod.onApplicationEvent(CustomApplicationEvent)"),
				titles(editor.getCodeLenses("CustomApplicationEvent", 1)));
	}

	@Test
	void typesNoListenerListensToHaveNoListenerCodeLenses() throws Exception {
		Editor editor = open(eventsProject, "src/main/java/com/example/events/demo/CustomEventPublisher.java");

		assertEquals(List.of(), listenerTitles(editor.getCodeLenses()));
	}

	@Test
	void listenersOfAComposedAnnotationAndOnATypeVariable() throws Exception {
		assertEquals(List.of(
				INCOMING_CALL + "OrderListeners.onAnyOrderEvent(OrderEvent)",
				INCOMING_CALL + "OrderListeners.onPlaced()"),
				titles(open(variantsProject, "src/main/java/com/example/events/variants/OrderPlaced.java").getCodeLenses("OrderPlaced", 1)));

		// onPlaced lists OrderPlaced only, not its supertype
		assertEquals(List.of(INCOMING_CALL + "OrderListeners.onAnyOrderEvent(OrderEvent)"),
				titles(open(variantsProject, "src/main/java/com/example/events/variants/OrderEvent.java").getCodeLenses("OrderEvent", 1)));
	}

	/**
	 * Also the listener on its payload events: Spring wraps a published record, which is no
	 * {@code ApplicationEvent}, into a {@code PayloadApplicationEvent}.
	 */
	@Test
	void listenersOfARecord() throws Exception {
		Editor editor = open(variantsProject, "src/main/java/com/example/events/variants/OrderCancelled.java");

		assertEquals(List.of(
				INCOMING_CALL + "ShippingListeners.on(OrderCancelled)",
				INCOMING_CALL + "ShippingListeners.onCancelledPayload(PayloadApplicationEvent)"),
				titles(editor.getCodeLenses("OrderCancelled", 1)));
	}

	@Test
	void listenerOfANestedRecordIsShownAboveTheNestedTypeOnly() throws Exception {
		Editor editor = open(variantsProject, "src/main/java/com/example/events/variants/Order.java");

		assertEquals(List.of(INCOMING_CALL + "ShippingListeners.on(Completed)"), titles(editor.getCodeLenses("Completed", 1)));
		assertEquals(List.of(), titles(editor.getCodeLenses("Order", 1)));
	}

	/**
	 * The listeners come from the project of the event type only: a type of the same name in another
	 * project doesn't get the listeners test-events-listener-variants has for its own type.
	 */
	@Test
	void listenersOfOtherProjectsAreNotShown() throws Exception {
		Editor editor = harness.newEditor(LanguageId.JAVA, """
				package com.example.events.variants;

				public class OrderEvent {
				}
				""", eventsProject.toPath().resolve("src/main/java/com/example/events/variants/OrderEvent.java").toUri().toASCIIString());

		assertEquals(List.of(), listenerTitles(editor.getCodeLenses()));
	}

	/**
	 * The supertypes come from the editor, not from the index - a listener on a supertype shows up
	 * as soon as the type extends it, before the file is saved.
	 */
	@Test
	void supertypeAddedInTheEditorBringsItsListeners() throws Exception {
		Path file = variantsProject.toPath().resolve("src/main/java/com/example/events/variants/OrderCancelled.java");
		Editor editor = harness.newEditor(LanguageId.JAVA, """
				package com.example.events.variants;

				public class OrderCancelled extends OrderEvent {
				}
				""", file.toUri().toASCIIString());

		assertEquals(List.of(
				INCOMING_CALL + "OrderListeners.onAnyOrderEvent(OrderEvent)",
				INCOMING_CALL + "ShippingListeners.on(OrderCancelled)",
				INCOMING_CALL + "ShippingListeners.onCancelledPayload(PayloadApplicationEvent)"),
				titles(editor.getCodeLenses("OrderCancelled", 1)));
	}

	@Test
	void noCodeLensesWhenTurnedOffBySetting() throws Exception {
		harness.changeConfiguration(Map.of("boot-java", Map.of("java", Map.of(SETTING, false))));
		indexer.waitOperation().get(15, TimeUnit.SECONDS);

		Editor editor = open(eventsProject, "src/main/java/com/example/events/demo/CustomEvent.java");

		assertEquals(List.of(), listenerTitles(editor.getCodeLenses()));
	}

	@Test
	void noCodeLensesWhenTurnedOffByFeatureFlag() throws Exception {
		harness.changeConfiguration(Map.of("boot-java", Map.of(
				"java", Map.of(SETTING, true),
				"feature-flags", Map.of("event-listener-code-lens", false))));
		indexer.waitOperation().get(15, TimeUnit.SECONDS);

		Editor editor = open(eventsProject, "src/main/java/com/example/events/demo/CustomEvent.java");

		assertEquals(List.of(), listenerTitles(editor.getCodeLenses()));
	}

	private Editor open(File project, String path) throws Exception {
		Path file = project.toPath().resolve(path);
		return harness.newEditor(LanguageId.JAVA, Files.readString(file), file.toUri().toASCIIString());
	}

	private static List<String> titles(List<? extends CodeLens> codeLenses) {
		return codeLenses.stream().map(codeLens -> codeLens.getCommand().getTitle()).toList();
	}

	/**
	 * Only this provider's code lenses - others may still add code lenses to the same file.
	 */
	private static List<String> listenerTitles(List<? extends CodeLens> codeLenses) {
		return titles(codeLenses).stream().filter(title -> title.startsWith(INCOMING_CALL)).toList();
	}

}
