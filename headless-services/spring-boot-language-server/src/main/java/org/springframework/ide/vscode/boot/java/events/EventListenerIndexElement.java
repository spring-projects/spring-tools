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
package org.springframework.ide.vscode.boot.java.events;

import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.SymbolKind;
import org.springframework.ide.vscode.commons.protocol.spring.AbstractSpringIndexElement;
import org.springframework.ide.vscode.commons.protocol.spring.AnnotationMetadata;
import org.springframework.ide.vscode.commons.protocol.spring.SymbolElement;

/**
 * @author Martin Lippert
 */
public class EventListenerIndexElement extends AbstractSpringIndexElement implements SymbolElement {

	private final String eventType;
	private final Set<String> eventClasses;
	private final Location location;
	private final String containerBeanType;
	private final String methodName;
	private final AnnotationMetadata[] annotations;
	private final String contentHash;

	/**
	 * @param eventType the type of the listener method's single parameter, see {@link #getEventType()}
	 * @param eventClasses the event classes the listener annotation lists, see {@link #getEventClasses()}
	 */
	public EventListenerIndexElement(String eventType, Set<String> eventClasses, Location location, String containerBeanType, String methodName,
			AnnotationMetadata[] annotations, String contentHash) {
		this.eventType = eventType;
		// without the names of classes that did not resolve
		this.eventClasses = eventClasses == null ? Set.of()
				: eventClasses.stream().filter(name -> name != null && !name.isEmpty()).collect(Collectors.toUnmodifiableSet());
		this.location = location;
		this.containerBeanType = containerBeanType;
		this.methodName = methodName;
		this.annotations = annotations;
		this.contentHash = contentHash;
	}

	/**
	 * The type of the listener method's single parameter, as a JDT-style qualified name - the
	 * erasure of a type variable, the way Spring resolves it - empty when the method has none (an
	 * {@code @EventListener(classes = ...)} method without parameters).
	 */
	public String getEventType() {
		return eventType;
	}

	/**
	 * The event classes the listener annotation lists in its {@code classes} (or {@code value})
	 * attribute - {@code @EventListener} itself, {@code @TransactionalEventListener}, or any other
	 * annotation meta-annotated with {@code @EventListener} - as JDT-style qualified names. Empty
	 * when it lists none, and for an {@code ApplicationListener} implementation.
	 */
	public Set<String> getEventClasses() {
		return eventClasses;
	}
	
	public AnnotationMetadata[] getAnnotations() {
		return annotations;
	}

	public Location getLocation() {
		return location;
	}

	public String getContainerBeanType() {
		return containerBeanType;
	}

	/**
	 * The name of the listener method.
	 */
	public String getMethodName() {
		return methodName;
	}

	/**
	 * The event types this listener receives: the {@linkplain #getEventClasses() event classes} of
	 * its annotation, if it lists any - Spring ignores the parameter type then - or else the type of
	 * its parameter. Each of them also receives its subtypes, which this does not resolve.
	 *
	 * @return JDT-style qualified names - empty for a listener without either
	 */
	public Set<String> getListenedEventTypes() {
		if (eventClasses != null && !eventClasses.isEmpty()) {
			return eventClasses;
		}
		return eventType == null || eventType.isEmpty() ? Set.of() : Set.of(eventType);
	}

	/**
	 * Hashed over the whole listener method, so that changes to its body show up as changes of
	 * the listener.
	 */
	@Override
	public String getContentHash() {
		return contentHash;
	}

	@Override
	public DocumentSymbol getDocumentSymbol() {
		DocumentSymbol symbol = new DocumentSymbol();
		symbol.setName("listens on: " + getSimpleType(eventType));
		symbol.setKind(SymbolKind.Event);
		symbol.setRange(location.getRange());
		symbol.setSelectionRange(location.getRange());
		
		return symbol;
	}
	
	private String getSimpleType(String fullyQualifiedType) {
		int index = fullyQualifiedType.lastIndexOf('.');
		if (index > 0 && index < fullyQualifiedType.length()) {
			return fullyQualifiedType.substring(index + 1);
		}
		else {
			return fullyQualifiedType;
		}
	}

}
