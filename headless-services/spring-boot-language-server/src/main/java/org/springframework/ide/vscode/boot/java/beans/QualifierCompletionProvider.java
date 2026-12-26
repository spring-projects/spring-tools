/*******************************************************************************
 * Copyright (c) 2024, 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.beans;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.PrimitiveType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.java.Annotations;
import org.springframework.ide.vscode.boot.java.annotations.AnnotationAttributeCompletionProvider;
import org.springframework.ide.vscode.boot.java.annotations.AnnotationAttributeProposal;
import org.springframework.ide.vscode.boot.java.utils.ASTUtils;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.util.ClassUtils;

/**
 * @author Martin Lippert
 * @author 박재홍
 */
public class QualifierCompletionProvider implements AnnotationAttributeCompletionProvider {
	
	private final SpringMetamodelIndex springIndex;

	public QualifierCompletionProvider(SpringMetamodelIndex springIndex) {
		this.springIndex = springIndex;
	}
	
	@Override
	public List<AnnotationAttributeProposal> getCompletionCandidates(IJavaProject project, ASTNode node) {

		Bean[] beans = this.springIndex.getBeansOfProject(project.getElementName());
		
		Annotation annotation = findAnnotation(node);
		ASTNode declaration = annotation != null ? annotation.getParent() : null;

		Stream<String> candidates = findAllQualifiers(beans);
		if (!(declaration instanceof AbstractTypeDeclaration)
				&& !(declaration instanceof MethodDeclaration method && ASTUtils.getBeanAnnotation(method) != null)) {
			ITypeBinding injectionType = getInjectionType(declaration);
			Stream<String> beanNames = Arrays.stream(beans)
					.filter(bean -> injectionType == null || matchesInjectionType(bean, injectionType, node.getAST()))
					.map(Bean::getName);
			candidates = Stream.concat(candidates, beanNames);
		}

		return candidates
				.distinct()
				.map(qualifier -> new AnnotationAttributeProposal(qualifier))
				.collect(Collectors.toList());
	}

	private Stream<String> findAllQualifiers(Bean[] beans) {
		
		Stream<String> qualifiersFromBeans = Arrays.stream(beans)
				// annotations from beans themselves
				.flatMap(bean -> Arrays.stream(bean.getAnnotations()))
				.filter(annotation -> Annotations.QUALIFIER.equals(annotation.getAnnotationType()))
				.filter(annotation -> annotation.getAttributes() != null && annotation.getAttributes().containsKey("value") && annotation.getAttributes().get("value").length == 1)
				.map(annotation -> annotation.getAttributes().get("value")[0].getName());
		
		Stream<String> qualifiersFromInjectionPoints = Arrays.stream(beans)
				// annotations from beans themselves
				.filter(bean -> bean.getInjectionPoints() != null)
				.flatMap(bean -> Arrays.stream(bean.getInjectionPoints()))
				.filter(injectionPoint -> injectionPoint.getAnnotations() != null)
				.flatMap(injectionPoint -> Arrays.stream(injectionPoint.getAnnotations()))
				.filter(annotation -> Annotations.QUALIFIER.equals(annotation.getAnnotationType()))
				.filter(annotation -> annotation.getAttributes() != null && annotation.getAttributes().containsKey("value") && annotation.getAttributes().get("value").length == 1)
				.map(annotation -> annotation.getAttributes().get("value")[0].getName());
		
		return Stream.concat(qualifiersFromBeans, qualifiersFromInjectionPoints);
	}

	private boolean matchesInjectionType(Bean bean, ITypeBinding injectionType, AST ast) {
		// A Kotlin factory method with an inferred return type may be indexed as Object.
		String type = bean.getType();
		if (type == null || type.isBlank() || Object.class.getName().equals(type)) {
			return true;
		}
		if (PrimitiveType.toCode(type) != null) {
			// A primitive factory method return type is boxed when Spring creates the bean.
			ITypeBinding primitive = ast.resolveWellKnownType(type);
			return primitive == null || primitive.isAssignmentCompatible(injectionType);
		}
		return bean.isTypeCompatibleWith(injectionType.getQualifiedName());
	}

	private ITypeBinding getInjectionType(ASTNode declaration) {
		IVariableBinding variable = switch (declaration) {
			case SingleVariableDeclaration parameter -> parameter.resolveBinding();
			case FieldDeclaration field when field.fragments().size() == 1 ->
					((VariableDeclarationFragment) field.fragments().get(0)).resolveBinding();
			case null, default -> null;
		};
		ITypeBinding type = variable != null ? variable.getType() : null;
		// The declared type of a collection or wrapper may differ from the beans being injected.
		if (type == null || type.isRecovered() || type.isArray() || type.isTypeVariable()
				|| type.isParameterizedType() || type.isRawType() || Object.class.getName().equals(type.getQualifiedName())) {
			return null;
		}
		if (type.isPrimitive()) {
			Class<?> primitive = ClassUtils.resolvePrimitiveClassName(type.getName());
			if (primitive == null) {
				return null;
			}
			String wrapper = ClassUtils.resolvePrimitiveIfNecessary(primitive).getName();
			return declaration.getAST().resolveWellKnownType(wrapper);
		}
		return type;
	}

	private Annotation findAnnotation(ASTNode node) {
		while (node != null) {
			if (node instanceof Annotation) {
				return (Annotation) node;
			}
			node = node.getParent();
		}

		return null;
	}

}
