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
package org.springframework.ide.vscode.boot.java.commands;

import java.util.function.Function;

import org.eclipse.lsp4j.Location;
import org.springframework.ide.vscode.boot.java.events.EventListenerIndexElement;

/**
 * An event listener the structure view shows below the type of an event it receives, as a node
 * that navigates to the listener method. See {@link StructureElements#listenersOf}. The code lenses
 * above an event type in the editor show the same listeners - with the declaring type labelled by
 * its simple name rather than the way the tree labels types.
 *
 * <p>Unlike a {@link StructureMember}, not something the type declares, but a reference to a
 * method of another type - typically in another file, or even in an included dependency.
 *
 * @param declaringType the type declaring the listener method, as a JDT-style qualified name - may
 *        be {@code null} when its binding could not be resolved
 * @param methodName the name of the listener method
 * @param parameterType the declared type of the listener method's parameter, as a JDT-style
 *        qualified name - empty for a method without one
 * @param location where the listener method is declared, or {@code null} for one read from a JAR
 * @param bindingKey the JDT binding key the IDE can open a listener method read from a JAR by;
 *        {@code null} otherwise
 *
 * @author Martin Lippert
 */
public record StructureEventListener(String declaringType, String methodName, String parameterType, Location location, String bindingKey) {

	static final String LABEL_PREFIX = "listener: ";

	/**
	 * The listener the given index element stands for.
	 *
	 * @param location the element's location, or {@code null} for a JAR-scanned element - whose
	 *        location is only a placeholder
	 */
	public static StructureEventListener of(EventListenerIndexElement element, Location location, String bindingKey) {
		return new StructureEventListener(element.getContainerBeanType(), element.getMethodName(), element.getEventType(), location, bindingKey);
	}

	/**
	 * The label of the listener's node: {@code listener: Type.method(Parameter)} - the declaring type
	 * labelled the way the tree labels types, the parameter type by its simple name, which tells a
	 * listener on a supertype of the event apart from one on the event itself.
	 *
	 * @param typeLabels the label of a type, by its name - as the tree the node is part of labels types
	 */
	public String label(Function<String, String> typeLabels) {
		StringBuilder label = new StringBuilder(LABEL_PREFIX);

		if (declaringType != null && !declaringType.isEmpty()) {
			label.append(typeLabels.apply(declaringType));
			if (methodName != null) {
				label.append('.');
			}
		}

		if (methodName != null) {
			label.append(methodName).append('(').append(simpleName(parameterType)).append(')');
		}

		return label.toString();
	}

	/**
	 * The simple name of a JDT-style qualified type name, without type arguments -
	 * {@code PayloadApplicationEvent} for {@code org.springframework.context.PayloadApplicationEvent<com.example.Foo>}.
	 */
	public static String simpleName(String typeName) {
		if (typeName == null) {
			return "";
		}
		String erased = EventListenerLookup.erasure(typeName);
		return erased.substring(erased.lastIndexOf('.') + 1);
	}

}
