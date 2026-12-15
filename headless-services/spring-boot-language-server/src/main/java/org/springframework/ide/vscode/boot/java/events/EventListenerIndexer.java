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

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.IAnnotationBinding;
import org.eclipse.jdt.core.dom.IMemberValuePairBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.lsp4j.Location;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.java.utils.ASTUtils;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaContext;
import org.springframework.ide.vscode.commons.protocol.spring.AnnotationMetadata;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.commons.util.BadLocationException;
import org.springframework.ide.vscode.commons.util.text.DocumentRegion;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

/**
 * @author Martin Lippert
 */
public class EventListenerIndexer {
	
	private static final Logger log = LoggerFactory.getLogger(EventListenerIndexer.class);

	public static void indexEventListener(Bean component, Annotation node, SpringIndexerJavaContext context, TextDocument doc) {
		if (node == null) return;
		
		ASTNode parent = node.getParent();
		if (parent == null || !(parent instanceof MethodDeclaration)) return;
		
		MethodDeclaration method = (MethodDeclaration) parent;
		
		try {
//			String symbolLabel = createEventListenerSymbolLabel(node, method);

			// index element for event listener
			Collection<Annotation> annotationsOnMethod = ASTUtils.getAnnotations(method);
			AnnotationMetadata[] annotations = ASTUtils.getAnnotationsMetadata(annotationsOnMethod, doc);
			
			ITypeBinding eventType = getEventType(node, method);
			DocumentRegion nodeRegion = ASTUtils.nodeRegion(doc, method.getName());
			Location location = new Location(doc.getUri(), nodeRegion.asRange());

			String containerBeanType = null;
			TypeDeclaration type = ASTUtils.findDeclaringType(method);
			if (type != null) {
				ITypeBinding binding = type.resolveBinding();
				if (binding != null) {
					containerBeanType = binding.getQualifiedName();
				}
			}

			context.markAsOwnIndexElement(method);
			EventListenerIndexElement eventListenerIndexElement = new EventListenerIndexElement(eventType != null ? eventType.getQualifiedName() : "", getEventClasses(node),
					location, containerBeanType, method.getName().getIdentifier(), annotations, ASTUtils.contentHash(doc, method));
			component.addChild(eventListenerIndexElement);
			
		} catch (BadLocationException e) {
			log.error("", e);
		}
	}
	
	public static String createEventListenerSymbolLabel(Annotation node, MethodDeclaration method) {
		// event listener annotation type
		String annotationTypeName = getAnnotationTypeName(node);
		ITypeBinding eventType = getEventType(node, method);
		
		if (annotationTypeName != null) {
			return "@" + annotationTypeName + (eventType != null ? " (" + eventType.getName() + ")" : "");
		}
		else {
			return node.toString();
		}
	}
	
	public static ITypeBinding getEventType(Annotation node, MethodDeclaration method) {
		List<?> parameters = method.parameters();
		if (parameters != null && parameters.size() == 1) {
			SingleVariableDeclaration param = (SingleVariableDeclaration) parameters.get(0);
			
			IVariableBinding paramBinding = param.resolveBinding();
			if (paramBinding != null) {
				return eventTypeOf(paramBinding.getType());
			}
		}

		return null;
	}

	/**
	 * The event type a listener parameter of the given type receives: the type itself - or for a
	 * type variable ({@code <E extends OrderEvent> void on(E event)}) its erasure, the leftmost
	 * bound, which is what Spring resolves it to.
	 */
	public static ITypeBinding eventTypeOf(ITypeBinding parameterType) {
		if (parameterType != null && (parameterType.isTypeVariable() || parameterType.isCapture() || parameterType.isWildcardType())) {
			return parameterType.getErasure();
		}
		return parameterType;
	}

	/**
	 * The event classes the given listener annotation lists in its {@code classes} attribute, or
	 * else in its {@code value} attribute - whether the annotation is {@code @EventListener} itself
	 * or one meta-annotated with it. Only class values count: another annotation's {@code value} is
	 * no event class ({@code @MyListener("some-id")}), and neither is a class that does not resolve.
	 */
	public static Set<String> getEventClasses(Annotation node) {
		IAnnotationBinding binding = node.resolveAnnotationBinding();
		if (binding == null) {
			return Set.of();
		}

		for (String attribute : List.of("classes", "value")) {
			Set<String> result = new LinkedHashSet<>();

			for (IMemberValuePairBinding pair : binding.getDeclaredMemberValuePairs()) {
				if (attribute.equals(pair.getName())) {
					Object value = pair.getValue();
					Object[] values = value instanceof Object[] array ? array : new Object[] { value };

					for (Object element : values) {
						if (element instanceof ITypeBinding type && !type.isRecovered()) {
							result.add(type.getQualifiedName());
						}
					}
				}
			}

			if (!result.isEmpty()) {
				return result;
			}
		}

		return Set.of();
	}

	public static String getAnnotationTypeName(Annotation node) {
		ITypeBinding typeBinding = node.resolveTypeBinding();
		if (typeBinding != null) {
			return typeBinding.getName();
		}
		else {
			return null;
		}
	}


}
