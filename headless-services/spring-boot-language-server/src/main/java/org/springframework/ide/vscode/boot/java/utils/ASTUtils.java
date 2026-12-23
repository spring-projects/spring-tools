/*******************************************************************************
 * Copyright (c) 2017, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.utils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.apache.commons.codec.digest.DigestUtils;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.ArrayInitializer;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CastExpression;
import org.eclipse.jdt.core.dom.IExtendedModifier;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ConditionalExpression;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.IAnnotationBinding;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMemberValuePairBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.InfixExpression;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.MarkerAnnotation;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.ParenthesizedExpression;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.StringLiteral;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.TypeLiteral;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Range;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.java.Annotations;
import org.springframework.ide.vscode.boot.java.annotations.AnnotationHierarchies;
import org.springframework.ide.vscode.boot.java.jdt.imports.ImportRewrite;
import org.springframework.ide.vscode.boot.java.lombok.LombokConstructors;
import org.springframework.ide.vscode.boot.java.lombok.LombokConstructors.GeneratedConstructor;
import org.springframework.ide.vscode.boot.java.lombok.LombokConstructors.GeneratedParameter;
import org.springframework.ide.vscode.boot.java.lombok.LombokSettings;
import org.springframework.ide.vscode.boot.java.reconcilers.ReconcileUtils;
import org.springframework.ide.vscode.commons.languageserver.completion.DocumentEdits;
import org.springframework.ide.vscode.commons.protocol.spring.AnnotationAttributeValue;
import org.springframework.ide.vscode.commons.protocol.spring.AnnotationMetadata;
import org.springframework.ide.vscode.commons.protocol.spring.DefaultValues;
import org.springframework.ide.vscode.commons.protocol.spring.InjectionPoint;
import org.springframework.ide.vscode.commons.util.BadLocationException;
import org.springframework.ide.vscode.commons.util.text.DocumentRegion;
import org.springframework.ide.vscode.commons.util.text.IDocument;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

import com.google.common.collect.ImmutableList;

public class ASTUtils {

	private static final Logger log = LoggerFactory.getLogger(ASTUtils.class);
	
	public static DocumentRegion nameRegion(TextDocument doc, Annotation annotation) {
		int start = annotation.getTypeName().getStartPosition();
		int end = start + annotation.getTypeName().getLength();
		if (doc.getSafeChar(start - 1) == '@') {
			start--;
		}
		return new DocumentRegion(doc, start, end);
	}

	public static Optional<Range> nameRange(TextDocument doc, Annotation annotation) {
		try {
			return Optional.of(nameRegion(doc, annotation).asRange());
		} catch (Exception e) {
			log.error("", e);
			return Optional.empty();
		}
	}

	/**
	 * Region that covers the value of an annotation attribute expression. For a plain string
	 * literal the surrounding quotes are stripped, so the region covers the string content only.
	 * For anything else (a concatenation, a constant reference, ...) there is no single quoted
	 * literal to unwrap, so the region covers the whole expression.
	 */
	public static DocumentRegion valueRegion(TextDocument doc, Expression exp) {
		DocumentRegion nodeRegion = nodeRegion(doc, exp);
		if (exp instanceof StringLiteral) {
			if (nodeRegion.startsWith("\"")) {
				nodeRegion = nodeRegion.subSequence(1);
			}
			if (nodeRegion.endsWith("\"")) {
				nodeRegion = nodeRegion.subSequence(0, nodeRegion.getLength()-1);
			}
		}
		return nodeRegion;
	}


	public static DocumentRegion nodeRegion(TextDocument doc, ASTNode node) {
		int start = node.getStartPosition();
		int end = start + node.getLength();
		return new DocumentRegion(doc, start, end);
	}

	/**
	 * A hash of the exact source text that the given AST node spans, used to tell whether the source
	 * behind an index element changed, even when nothing about the element itself looks different.
	 * <p>
	 * Hashes the raw source, so reformatting and comment-only edits count as changes, too. Truncated
	 * to 12 hex characters: this value travels with every node of the logical structure tree and is
	 * persisted in every structure baseline, and 48 bits are plenty to detect a change.
	 */
	public static String contentHash(TextDocument doc, ASTNode node) {
		if (doc == null || node == null) {
			return null;
		}
		return hashOf(nodeRegion(doc, node).toString());
	}

	/**
	 * Same as {@link #contentHash(TextDocument, ASTNode)}, but leaves the source of the given nested
	 * nodes out of the hash.
	 * <p>
	 * Used for the members that get a tree node of their own: their changes are reported on that
	 * node, so counting them in the enclosing type's hash as well would light up the type for every
	 * edit inside any of its methods. What is left - fields, plain methods, the type's own
	 * annotations and supertypes - has no node of its own, so it has to keep counting here.
	 */
	public static String contentHash(TextDocument doc, ASTNode node, Collection<? extends ASTNode> excluded) {
		if (doc == null || node == null) {
			return null;
		}
		if (excluded == null || excluded.isEmpty()) {
			return contentHash(doc, node);
		}

		String text = nodeRegion(doc, node).toString();
		int start = node.getStartPosition();

		StringBuilder kept = new StringBuilder(text.length());
		int cursor = 0;

		for (ASTNode skip : excluded.stream().sorted(Comparator.comparingInt(ASTNode::getStartPosition)).toList()) {
			int from = skip.getStartPosition() - start;
			int to = from + skip.getLength();

			// ignore anything that isn't cleanly nested inside this node, or that overlaps a span
			// already skipped, rather than producing a garbled hash out of it
			if (from < cursor || to > text.length()) {
				continue;
			}

			kept.append(text, cursor, from);
			cursor = to;
		}
		kept.append(text, cursor, text.length());

		return hashOf(kept.toString());
	}

	private static String hashOf(String text) {
		return DigestUtils.md5Hex(text).substring(0, 12);
	}

	public static Optional<Expression> getAttribute(Annotation annotation, String name) {
		if (annotation == null) {
			return Optional.empty();
		}
		
		try {

			if (annotation.isSingleMemberAnnotation() && name.equals("value")) {
				SingleMemberAnnotation sma = (SingleMemberAnnotation) annotation;
				return Optional.ofNullable(sma.getValue());
				
			} else if (annotation.isNormalAnnotation()) {
				NormalAnnotation na = (NormalAnnotation) annotation;
				Object attributeObjs = na.getStructuralProperty(NormalAnnotation.VALUES_PROPERTY);
				if (attributeObjs instanceof List) {
					for (Object atrObj : (List<?>)attributeObjs) {
						if (atrObj instanceof MemberValuePair) {
							MemberValuePair mvPair = (MemberValuePair) atrObj;
							if (name.equals(mvPair.getName().getIdentifier())) {
								return Optional.ofNullable(mvPair.getValue());
							}
						}
					}
				}
			}
		} catch (Exception e) {
			log.error("", e);
		}

		return Optional.empty();
	}

	/**
	 * An annotation attribute value that a cursor position points at, together with the resolved
	 * string value of that attribute.
	 *
	 * @param annotation the annotation the attribute belongs to
	 * @param annotationType fully qualified name of the annotation type
	 * @param attributeName name of the attribute ({@code "value"} for a single-member annotation)
	 * @param valueExpression the complete expression that makes up the attribute value, or one
	 *        element of it when the attribute value is an array
	 * @param value the resolved string value, or {@code null} if it cannot be resolved
	 */
	public record AnnotationAttribute(Annotation annotation, String annotationType, String attributeName,
			Expression valueExpression, String value) {
	}

	/**
	 * Walks up from a node found at a cursor offset to the expression that makes up a complete
	 * annotation attribute value, or a complete element of an attribute value array.
	 * <p>
	 * This is what makes concatenated values work for cursor-driven features: a cursor inside
	 * {@code @Qualifier("qual" + "ifier")} lands on one of the two string literals, and only the
	 * enclosing {@link InfixExpression} carries the full value.
	 *
	 * @return the attribute value expression, or {@code null} if the given node is not inside one
	 */
	public static Expression getAttributeValueExpressionAt(ASTNode nodeAtOffset) {
		ASTNode node = nodeAtOffset;
		while (node != null
				&& !(node.getParent() instanceof Annotation)
				&& !(node.getParent() instanceof MemberValuePair)
				&& !(node.getParent() instanceof ArrayInitializer)) {
			node = node.getParent();
		}
		return node instanceof Expression expression ? expression : null;
	}

	/**
	 * Like {@link #getAttributeValueExpressionAt(ASTNode)}, but falls back to the node itself when
	 * it is not part of an annotation attribute value, so that plain expressions keep working.
	 */
	public static Expression getValueExpressionAt(ASTNode nodeAtOffset) {
		Expression attributeValue = getAttributeValueExpressionAt(nodeAtOffset);
		if (attributeValue != null) {
			return attributeValue;
		}
		return nodeAtOffset instanceof Expression expression ? expression : null;
	}

	/**
	 * Resolves the annotation attribute a cursor offset points at, including the attribute name and
	 * the resolved string value. Handles concatenated values via
	 * {@link #getAttributeValueExpressionAt(ASTNode)}.
	 */
	public static Optional<AnnotationAttribute> resolveAnnotationAttributeAt(ASTNode nodeAtOffset) {
		Expression valueExpression = getAttributeValueExpressionAt(nodeAtOffset);
		if (valueExpression == null) {
			return Optional.empty();
		}

		ASTNode parent = valueExpression.getParent();
		if (parent instanceof ArrayInitializer) {
			parent = parent.getParent();
		}

		String attributeName;
		Annotation annotation;

		if (parent instanceof MemberValuePair pair) {
			attributeName = pair.getName().getIdentifier();
			annotation = pair.getParent() instanceof Annotation a ? a : null;
		}
		else if (parent instanceof Annotation a) {
			attributeName = "value";
			annotation = a;
		}
		else {
			return Optional.empty();
		}

		if (annotation == null) {
			return Optional.empty();
		}

		IAnnotationBinding binding = annotation.resolveAnnotationBinding();
		if (binding == null || binding.getAnnotationType() == null) {
			return Optional.empty();
		}

		return Optional.of(new AnnotationAttribute(annotation, binding.getAnnotationType().getQualifiedName(),
				attributeName, valueExpression, getExpressionValueAsString(valueExpression)));
	}

	/**
	 * For case where a expression can be either a String or a array of Strings and
	 * we are interested in the first element of the array. (I.e. typical case
	 * when annotation attribute is of type String[] (because Java allows using a single
	 * value as a convenient syntax for writing an array of length 1 in that case.
	 */
	public static Optional<String> getFirstString(Expression exp) {
		if (exp instanceof ArrayInitializer) {
			ArrayInitializer array = (ArrayInitializer) exp;
			Object objs = array.getStructuralProperty(ArrayInitializer.EXPRESSIONS_PROPERTY);
			if (objs instanceof List) {
				List<?> list = (List<?>) objs;
				if (!list.isEmpty()) {
					Object firstObj = list.get(0);
					if (firstObj instanceof Expression) {
						return getFirstString((Expression) firstObj);
					}
				}
			}
			return Optional.empty();
		}
		return Optional.ofNullable(getExpressionValueAsString(exp));
	}

	public static TypeDeclaration findDeclaringType(ASTNode node) {
		while (node != null && !(node instanceof TypeDeclaration)) {
			node = node.getParent();
		}

		return node != null ? (TypeDeclaration) node : null;
	}

	public static boolean hasExactlyOneConstructor(TypeDeclaration typeDecl) {
		boolean oneFound = false;
		MethodDeclaration[] methods = typeDecl.getMethods();
		for (MethodDeclaration methodDeclaration : methods) {
			if (methodDeclaration.isConstructor()) {
				if (oneFound) {
					return false;
				} else {
					oneFound = true;
				}
			}
		}
		return oneFound;
	}

	/**
	 * Returns the source offset to use as the start of a code-lens range for a
	 * body declaration (method or type) so that clients render the lens between
	 * any Javadoc comment and the first annotation / modifier — i.e. above
	 * annotations but below Javadoc.
	 *
	 * <p>The LSP spec ties the visible position of a code-lens to the line on
	 * which its range starts, so returning the offset of the first modifier
	 * (annotation or keyword such as {@code public}) rather than the start of
	 * the whole node (which includes Javadoc) achieves the desired placement.
	 */
	@SuppressWarnings("unchecked")
	public static int bodyDeclarationAnchorOffset(BodyDeclaration node) {
		List<IExtendedModifier> modifiers = node.modifiers();
		if (!modifiers.isEmpty() && modifiers.get(0) instanceof ASTNode first) {
			return first.getStartPosition();
		}
		if (node instanceof MethodDeclaration method && method.getReturnType2() != null) {
			return method.getReturnType2().getStartPosition();
		}
		if (node instanceof AbstractTypeDeclaration type) {
			return type.getName().getStartPosition();
		}
		return node.getStartPosition();
	}

	public static MethodDeclaration getAnnotatedMethod(Annotation annotation) {
		ASTNode parent = annotation.getParent();
		if (parent instanceof MethodDeclaration) {
			return (MethodDeclaration)parent;
		}
		return null;
	}

	public static TypeDeclaration getAnnotatedType(Annotation annotation) {
		ASTNode parent = annotation.getParent();
		if (parent instanceof TypeDeclaration) {
			return (TypeDeclaration)parent;
		}
		return null;
	}

	public static String getLiteralValue(StringLiteral node) {
		synchronized (node.getAST()) {
			return node.getLiteralValue();
		}
	}

	/**
	 * Returns the string value of a named annotation attribute, or {@code null} if the
	 * attribute is absent or cannot be resolved to a string.
	 */
	public static String getAnnotationAttributeAsString(Annotation annotation, String attributeName) {
		return getAttribute(annotation, attributeName)
				.map(ASTUtils::getExpressionValueAsString)
				.orElse(null);
	}

	/**
	 * Collects types referenced by field or enum constants appearing anywhere in an expression tree.
	 * Use together with {@link #getExpressionValueAsString(Expression, Consumer)} so dependencies are
	 * recorded for nested references (e.g. {@code "/api/" + OtherClass.PATH}) as well as top-level names.
	 */
	public static void collectTypeDependenciesForConstantExpression(Expression exp, Consumer<ITypeBinding> dependencies) {
		if (exp == null) {
			return;
		}
		if (exp instanceof StringLiteral) {
			return;
		}
		if (exp instanceof Name name) {
			IBinding binding = name.resolveBinding();
			if (binding != null && binding.getKind() == IBinding.VARIABLE) {
				IVariableBinding varBinding = (IVariableBinding) binding;
				ITypeBinding klass = varBinding.getDeclaringClass();
				if (klass != null) {
					dependencies.accept(klass);
				}
			}
			return;
		}
		if (exp instanceof InfixExpression infix) {
			collectTypeDependenciesForConstantExpression(infix.getLeftOperand(), dependencies);
			collectTypeDependenciesForConstantExpression(infix.getRightOperand(), dependencies);
			for (Object extended : infix.extendedOperands()) {
				collectTypeDependenciesForConstantExpression((Expression) extended, dependencies);
			}
			return;
		}
		if (exp instanceof ParenthesizedExpression paren) {
			collectTypeDependenciesForConstantExpression(paren.getExpression(), dependencies);
			return;
		}
		if (exp instanceof ConditionalExpression cond) {
			collectTypeDependenciesForConstantExpression(cond.getExpression(), dependencies);
			collectTypeDependenciesForConstantExpression(cond.getThenExpression(), dependencies);
			collectTypeDependenciesForConstantExpression(cond.getElseExpression(), dependencies);
			return;
		}
		if (exp instanceof CastExpression cast) {
			collectTypeDependenciesForConstantExpression(cast.getExpression(), dependencies);
		}
	}

	/**
	 * Convenience variant of {@link #getExpressionValueAsString(Expression, Consumer)} for callers
	 * that are not interested in the types referenced by constants inside the expression.
	 */
	public static String getExpressionValueAsString(Expression exp) {
		return getExpressionValueAsString(exp, dependency -> {});
	}

	public static String getExpressionValueAsString(Expression exp, Consumer<ITypeBinding> dependencies) {
		if (exp == null) {
			return null;
		}
		collectTypeDependenciesForConstantExpression(exp, dependencies);
		if (exp instanceof StringLiteral) {
			return getLiteralValue((StringLiteral) exp);
		} else if (exp instanceof Name) {
			
			IBinding binding = ((Name) exp).resolveBinding();
			if (binding != null && binding.getKind() == IBinding.VARIABLE) {

				IVariableBinding varBinding = (IVariableBinding) binding;

				Object constValue = varBinding.getConstantValue();
				if (constValue != null) {
					return constValue.toString();
				}
			}
			if (exp instanceof QualifiedName) {
				return getExpressionValueAsString(((QualifiedName) exp).getName(), dependencies);
			}
			else if (exp instanceof SimpleName) {
				return ((SimpleName) exp).getIdentifier();
			}
		} else {
			Object constValue = exp.resolveConstantExpressionValue();
			if (constValue != null) {
				return constValue.toString();
			}
		}
		
		return null;
	}

	@SuppressWarnings("unchecked")
	public static String[] getExpressionValueAsArray(Expression exp, Consumer<ITypeBinding> dependencies) {
		if (exp instanceof ArrayInitializer) {
			ArrayInitializer array = (ArrayInitializer) exp;
			return ((List<Expression>) array.expressions()).stream().map(e -> getExpressionValueAsString(e, dependencies))
					.filter(Objects::nonNull).toArray(String[]::new);
		} else {
			String rm = getExpressionValueAsString(exp, dependencies);
			if (rm != null) {
				return new String[] { rm };
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	public static List<Expression> expandExpressionsFromPotentialArray(Expression exp) {
		if (exp instanceof ArrayInitializer array) {
			return ((List<Expression>)array.expressions());
		}
		else {
			return List.of(exp);
		}
	}

	public static Collection<Annotation> getAnnotations(AbstractTypeDeclaration abstractTypeDeclaration) {
		if (abstractTypeDeclaration instanceof TypeDeclaration typeDeclaration) {
			return getAnnotations(typeDeclaration);
		}
		else if (abstractTypeDeclaration instanceof RecordDeclaration recordDeclaration) {
			return getAnnotations(recordDeclaration);
		}
		else if (abstractTypeDeclaration instanceof AnnotationTypeDeclaration annotationTypeDeclaration) {
			return getAnnotations(annotationTypeDeclaration);
		}
		else {
			return null;
		}
	}
	
	public static Collection<Annotation> getAnnotations(TypeDeclaration typeDeclaration) {
		return getAnnotationsFromModifiers(typeDeclaration.getStructuralProperty(TypeDeclaration.MODIFIERS2_PROPERTY));
	}
	
	public static Collection<Annotation> getAnnotations(RecordDeclaration recordDeclaration) {
		return getAnnotationsFromModifiers(recordDeclaration.getStructuralProperty(RecordDeclaration.MODIFIERS2_PROPERTY));
	}
	
	public static Collection<Annotation> getAnnotations(AnnotationTypeDeclaration annotationTypeDeclaration) {
		return getAnnotationsFromModifiers(annotationTypeDeclaration.getStructuralProperty(AnnotationTypeDeclaration.MODIFIERS2_PROPERTY));
	}
	
	public static Collection<Annotation> getAnnotations(MethodDeclaration methodDeclaration) {
		return getAnnotationsFromModifiers(methodDeclaration.getStructuralProperty(MethodDeclaration.MODIFIERS2_PROPERTY));
	}
	
	public static Collection<Annotation> getAnnotations(FieldDeclaration fieldDeclaration) {
		return getAnnotationsFromModifiers(fieldDeclaration.getStructuralProperty(FieldDeclaration.MODIFIERS2_PROPERTY));
	}
	
	public static Collection<Annotation> getAnnotations(SingleVariableDeclaration variableDeclaration) {
		return getAnnotationsFromModifiers(variableDeclaration.getStructuralProperty(SingleVariableDeclaration.MODIFIERS2_PROPERTY));
	}
	
	private static Collection<Annotation> getAnnotationsFromModifiers(Object modifiersObj) {
		if (modifiersObj instanceof List) {
			ImmutableList.Builder<Annotation> annotations = ImmutableList.builder();
			for (Object node : (List<?>)modifiersObj) {
				if (node instanceof Annotation) {
					annotations.add((Annotation) node);
				}
			}
			return annotations.build();
		}
		return ImmutableList.of();
	}
	
	public static Collection<Annotation> addEmbeddedAnnotations(Collection<Annotation> annotations) {
		List<Annotation> all = new ArrayList<>();
		
		for (Annotation annotation : annotations) {
			annotation.accept(new ASTVisitor() {
				public boolean visit(MarkerAnnotation node) {return all.add(node);};
				public boolean visit(SingleMemberAnnotation node) {return all.add(node);};
				public boolean visit(NormalAnnotation node) {return all.add(node);};
			});
		}
		
		return all;
	}

	public static String getAnnotationType(Annotation annotation) {
		ITypeBinding binding = annotation.resolveTypeBinding();
		if (binding != null) {
			return binding.getQualifiedName();
		}
		return null;
	}

	public static Optional<String> beanId(List<Object> modifiers) {
		return modifiers.stream()
				.filter(m -> m instanceof SingleMemberAnnotation)
				.map(m -> (SingleMemberAnnotation) m)
				.filter(m -> {
					ITypeBinding typeBinding = m.resolveTypeBinding();
					if (typeBinding != null) {
						return Annotations.QUALIFIER.equals(typeBinding.getQualifiedName());
					}
					return false;
				})
				.findFirst()
				.map(a -> a.getValue())
				.filter(e -> e != null)
				.map(e -> e.resolveConstantExpressionValue())
				.filter(o -> o instanceof String)
				.map(o -> (String) o);
	}

	public static Annotation getBeanAnnotation(MethodDeclaration method) {
		return getAnnotation(method, Annotations.BEAN);
	}
	
	public static Annotation getAnnotation(BodyDeclaration method, String annotationType) {
		List<?> modifiers = method.modifiers();
		for (Object modifier : modifiers) {
			if (modifier instanceof Annotation) {
				Annotation annotation = (Annotation) modifier;
				ITypeBinding typeBinding = annotation.resolveTypeBinding();
				if (typeBinding != null) {
					String fqName = typeBinding.getQualifiedName();
					if (annotationType.equals(fqName)) {
						return annotation;
					}
				}
			}
		}
		return null;
	}
	
	/**
	 * Whether the given type is annotated with one of the {@link Annotations#GENERATED_MARKERS markers}
	 * that code generators put on the types they generate (like Spring AOT's
	 * {@code @org.springframework.aot.generate.Generated}).
	 */
	public static boolean isGenerated(AbstractTypeDeclaration typeDeclaration) {
		for (Object modifier : typeDeclaration.modifiers()) {
			if (modifier instanceof Annotation annotation && isGeneratedMarker(annotation)) {
				return true;
			}
		}
		return false;
	}

	public static boolean containsOnlyGeneratedTypes(CompilationUnit cu) {
		List<?> types = cu.types();
		return !types.isEmpty() && types.stream()
				.allMatch(type -> type instanceof AbstractTypeDeclaration typeDeclaration && isGenerated(typeDeclaration));
	}

	private static boolean isGeneratedMarker(Annotation annotation) {
		ITypeBinding binding = annotation.resolveTypeBinding();
		if (binding != null && !binding.isRecovered()) {
			return Annotations.GENERATED_MARKERS.contains(binding.getQualifiedName());
		}
		// the annotation type does not resolve (yet) - recognize it by its name and the imports
		return annotation.getRoot() instanceof CompilationUnit cu
				&& ReconcileUtils.isApplicableTypeWithoutResolving(cu, Annotations.GENERATED_MARKERS, annotation.getTypeName());
	}

	public static boolean isAbstractClass(TypeDeclaration typeDeclaration) {
		List<?> modifiers = typeDeclaration.modifiers();
		for (Object object : modifiers) {
			if (object instanceof Modifier) {
				if (((Modifier) object).isAbstract()) {
					return true;
				}
			}
		}

		return false;
	}
	
	public static ITypeBinding findInTypeHierarchy(ITypeBinding resolvedType, Set<String> typesToCheck) {
		for (Iterator<ITypeBinding> itr = getHierarchyTypesBreadthFirstIterator(resolvedType); itr.hasNext();) {
			ITypeBinding b = itr.next();
			String fqn = b.isParameterizedType() ? b.getBinaryName() : b.getQualifiedName();
			if (typesToCheck.contains(fqn)) {
				return b;
			}
		}
		return null;
	}
	
	public static Optional<DocumentEdits> getImportsEdit(CompilationUnit cu, Collection<String> imprts, IDocument doc) {
		ImportRewrite rewrite =  ImportRewrite.create(cu, true);

		for (String imprt : imprts) {
			rewrite.addImport(imprt);
		}

		DocumentEdits edit = rewrite.createEdit(doc);

		return edit != null ?  Optional.of(edit) : Optional.empty();
	}

//	public static Collection<InjectionPoint> getInjectionPointsFromMethodParams(MethodDeclaration method, TextDocument doc) throws BadLocationException {
//		List<InjectionPoint> result = new ArrayList<>();
//		
//		List<?> parameters = method.parameters();
//		for (Object object : parameters) {
//			if (object instanceof VariableDeclaration) {
//				VariableDeclaration variable = (VariableDeclaration) object;
//				String name = variable.getName().toString();
//				
//				IVariableBinding variableBinding = variable.resolveBinding();
//				String type = variableBinding.getType().getQualifiedName();
//				
//				DocumentRegion region = ASTUtils.nodeRegion(doc, variable.getName());
//				Range range = doc.toRange(region);
//				
//				Location location = new Location(doc.getUri(), range);
//				AnnotationMetadata[] annotations = ASTUtils.getAnnotationsMetadata(variableBinding.getAnnotations());
//				
//				result.add(new InjectionPoint(name, type, location, annotations));
//			}
//		}
//		return result;
//	}
//
	/**
	 * Returns only the super types without the type itself.
	 * @param binding
	 * @return
	 */
	public static Set<String> findSupertypes(ITypeBinding binding) {
		Set<String> supertypesCollector = new HashSet<>();
		for (Iterator<String> itr = getHierarchyTypesFqNamesBreadthFirstIterator(binding); itr.hasNext();) {
			supertypesCollector.add(itr.next());
		}
		supertypesCollector.remove(binding.isParameterizedType() ? binding.getBinaryName() : binding.getQualifiedName());
		return supertypesCollector;
	}
	
	public static boolean isAnyTypeInHierarchy(ITypeBinding binding, Collection<String> typeFqns) {
		for (Iterator<String> itr = getHierarchyTypesFqNamesBreadthFirstIterator(binding); itr.hasNext();) {
			String fqn = itr.next();
			if (typeFqns.contains(fqn)) {
				return true;
			}
		}
		return false;
	}
	
	public static boolean areAllTypesInHierarchy(ITypeBinding binding, Collection<String> typeFqns) {
		HashSet<String> notFound = new HashSet<>(typeFqns);
		for (Iterator<String> itr = getHierarchyTypesFqNamesBreadthFirstIterator(binding); itr.hasNext() && !notFound.isEmpty();) {
			notFound.remove(itr.next());
		}
		return notFound.isEmpty();
	}
	
	private static void enqueueSuperTypes(Queue<ITypeBinding> q, ITypeBinding t) {
		for (ITypeBinding b : t.getInterfaces()) {
			if (b != null) {
				q.add(b);
			}
		}
		if (t.getSuperclass() != null) {
			q.add(t.getSuperclass());
		}
	}
	
	public static Iterator<ITypeBinding> getHierarchyTypesBreadthFirstIterator(ITypeBinding binding) {
		final Queue<ITypeBinding> q = new ArrayDeque<>(10);
		q.add(binding);
		return new Iterator<ITypeBinding>() {
			
			@Override
			public boolean hasNext() {
				return !q.isEmpty();
			}

			@Override
			public ITypeBinding next() {
				ITypeBinding t = q.poll();
				if (t == null) {
					throw new NoSuchElementException();
				}
				enqueueSuperTypes(q, t);
				return t;
			}
			
		};
	}
	
	public static Iterator<String> getHierarchyTypesFqNamesBreadthFirstIterator(ITypeBinding binding) {
		Iterator<ITypeBinding> itr = getHierarchyTypesBreadthFirstIterator(binding);
		return new Iterator<String>() {

			@Override
			public boolean hasNext() {
				return itr.hasNext();
			}

			@Override
			public String next() {
				ITypeBinding b = itr.next();
				return b.isParameterizedType() ? b.getBinaryName() : b.getQualifiedName();
			}
			
		};
	}
	
	public static InjectionPoint[] findInjectionPoints(MethodDeclaration method, TextDocument doc) throws BadLocationException {
		List<InjectionPoint> result = new ArrayList<>();
		findInjectionPoints(method, doc, result, false);
		
		return result.size() > 0 ? result.toArray(new InjectionPoint[result.size()]) : DefaultValues.EMPTY_INJECTION_POINTS;
	}
	
	public static InjectionPoint[] findInjectionPoints(AbstractTypeDeclaration abstractType, TextDocument doc) throws BadLocationException {
		if (abstractType instanceof TypeDeclaration type) {
			return findInjectionPointsForType(type, doc);
		}
		else {
			return DefaultValues.EMPTY_INJECTION_POINTS;
		}
	}
	
	public static InjectionPoint[] findInjectionPointsForType(TypeDeclaration type, TextDocument doc) throws BadLocationException {
		List<InjectionPoint> result = new ArrayList<>();

		// the constructors Lombok generates count as much as the ones written in source
		LombokSettings lombok = LombokSettings.get(type);
		List<GeneratedConstructor> generatedConstructors = lombok.enabled() ? LombokConstructors.of(type, lombok) : List.of();

		findInjectionPoints(type.getMethods(), generatedConstructors, doc, result);
		findInjectionPoints(type.getFields(), doc, result);

		return result.size() > 0 ? result.toArray(new InjectionPoint[result.size()]) : DefaultValues.EMPTY_INJECTION_POINTS;
	}

	private static void findInjectionPoints(MethodDeclaration[] methods, List<GeneratedConstructor> generatedConstructors, TextDocument doc,
			List<InjectionPoint> result) throws BadLocationException {
		int constructorCount = generatedConstructors.size();

		// special rule that if there is a single constructor, it doesn't have to have an autowired or inject annotation on it
		MethodDeclaration singleConstructor = null;

		for (MethodDeclaration method : methods) {
			if (method.isConstructor()) {
				constructorCount++;
				singleConstructor = method;
			}
		}

		if (constructorCount == 1) {
			if (singleConstructor != null) {
				findInjectionPoints(singleConstructor, doc, result, false);
			}
			else {
				findInjectionPoints(generatedConstructors.get(0), doc, result);
			}
		}

		// look for all methods with annotations (whether constructors or regular methods)
		for (MethodDeclaration method : methods) {
			findInjectionPoints(method, doc, result, true);
		}
		for (GeneratedConstructor constructor : generatedConstructors) {
			if (isAutowired(constructor.annotations())) {
				findInjectionPoints(constructor, doc, result);
			}
		}
	}

	/**
	 * The parameters of a constructor Lombok generates - each located at the field it is generated
	 * for, which is where the injected value ends up.
	 */
	private static void findInjectionPoints(GeneratedConstructor constructor, TextDocument doc, List<InjectionPoint> result) throws BadLocationException {
		for (GeneratedParameter parameter : constructor.parameters()) {
			IVariableBinding variableBinding = parameter.field().resolveBinding();
			if (variableBinding == null || variableBinding.getType() == null) {
				continue;
			}

			Range range = doc.toRange(ASTUtils.nodeRegion(doc, parameter.field().getName()));
			Location location = new Location(doc.getUri(), range);

			AnnotationMetadata[] annotations = getAnnotationsMetadata(parameter.annotations(), doc);

			result.add(new InjectionPoint(parameter.getName(), variableBinding.getType().getQualifiedName(), location, annotations));
		}
	}

	private static boolean isAutowired(Collection<Annotation> annotations) {
		for (Annotation annotation : annotations) {
			ITypeBinding binding = annotation.resolveTypeBinding();
			String qualifiedName = binding != null ? binding.getQualifiedName() : null;
			if (Annotations.AUTOWIRED.equals(qualifiedName)
					|| Annotations.INJECT_JAVAX.equals(qualifiedName)
					|| Annotations.INJECT_JAKARTA.equals(qualifiedName)) {
				return true;
			}
		}
		return false;
	}
	
	public static void findInjectionPoints(MethodDeclaration method, TextDocument doc, List<InjectionPoint> result, boolean checkForAnnotation) throws BadLocationException {

		Collection<Annotation> annotationsOnMethod = getAnnotations(method);
		
		if (checkForAnnotation) {
			boolean isAutowired = false;
			
			for (Annotation annotation : annotationsOnMethod) {
				String qualifiedName = annotation.resolveTypeBinding().getQualifiedName();
				if (Annotations.AUTOWIRED.equals(qualifiedName)
						|| Annotations.INJECT_JAVAX.equals(qualifiedName)
						|| Annotations.INJECT_JAKARTA.equals(qualifiedName)) {
					isAutowired = true;
				}
			}

			if (!isAutowired) {
				return;
			}
		}
		
		List<?> parameters = method.parameters();
		for (Object object : parameters) {
			if (object instanceof SingleVariableDeclaration) {
				SingleVariableDeclaration variable = (SingleVariableDeclaration) object;
				String name = variable.getName().toString();

				IVariableBinding variableBinding = variable.resolveBinding();
				String type = variableBinding.getType().getQualifiedName();
				
				DocumentRegion region = ASTUtils.nodeRegion(doc, variable.getName());
				Range range = doc.toRange(region);
				
				Location location = new Location(doc.getUri(), range);
				
				List<Annotation> allAnnotations = new ArrayList<>();
				
				// add method level annotations to each injection point only for autowired setter injection
				// (not for bean methods)
				if (checkForAnnotation) {
					allAnnotations.addAll(annotationsOnMethod);
				}
				
				allAnnotations.addAll(getAnnotations(variable));
				
				AnnotationMetadata[] annotations = getAnnotationsMetadata(allAnnotations, doc);
				
				result.add(new InjectionPoint(name, type, location, annotations));
			}
		}
	}

	private static void findInjectionPoints(FieldDeclaration[] fields, TextDocument doc, List<InjectionPoint> result) throws BadLocationException {
		for (FieldDeclaration field : fields) {
			findInjectionPoints(field, doc, result);
		}
	}

	private static void findInjectionPoints(FieldDeclaration field, TextDocument doc, List<InjectionPoint> result) throws BadLocationException {
		boolean autowiredField = false;
		
		List<Annotation> fieldAnnotations = new ArrayList<>();

		List<?> modifiers = field.modifiers();
		for (Object modifier : modifiers) {
			if (modifier instanceof Annotation) {
				Annotation annotation = (Annotation) modifier;
				fieldAnnotations.add(annotation);

				String qualifiedName = annotation.resolveTypeBinding().getQualifiedName();
				if (Annotations.AUTOWIRED.equals(qualifiedName)
						|| Annotations.INJECT_JAVAX.equals(qualifiedName)
						|| Annotations.INJECT_JAKARTA.equals(qualifiedName)
						|| Annotations.VALUE.equals(qualifiedName)) {
					autowiredField = true;
				}
			}
		}

		if (!autowiredField) {
			return;
		}
		
		List<?> fragments = field.fragments();
		for (Object fragment : fragments) {
			if (fragment instanceof VariableDeclarationFragment) {
				VariableDeclarationFragment varFragment = (VariableDeclarationFragment) fragment;
				String fieldName = varFragment.getName().toString();

				DocumentRegion region = ASTUtils.nodeRegion(doc, varFragment.getName());
				Range range = doc.toRange(region);
				Location fieldLocation = new Location(doc.getUri(), range);

				String fieldType = field.getType().resolveBinding().getQualifiedName();

				AnnotationMetadata[] annotationsMetadata = getAnnotationsMetadata(fieldAnnotations, doc);

				result.add(new InjectionPoint(fieldName, fieldType, fieldLocation, annotationsMetadata));
			}
		}
	}
	
	public static AnnotationMetadata[] getAnnotationsMetadata(Collection<Annotation> annotations, TextDocument doc) {
		return annotations.stream()
				.flatMap(annotation -> collectAllEmbeddedAnnotations(annotation))
				.map(annotation -> createAnnotationMetadataFrom(annotation, doc))
				.toArray(AnnotationMetadata[]::new);
	}
	
	public static AnnotationMetadata getAnnotationsMetadata(IAnnotationBinding metaAnnotationBinding, TextDocument doc) {
		return new AnnotationMetadata(metaAnnotationBinding.getName(), metaAnnotationBinding.getAnnotationType().getQualifiedName(), true, null, getAttributes(metaAnnotationBinding));
	}
	
	public static List<AnnotationMetadata> extractAnnotationMetadata(Collection<Annotation> annotationsOnType, TextDocument doc, AnnotationHierarchies annotationHierarchies) {
		List<AnnotationMetadata> result = new ArrayList<>();

		// direct annotations
		result.addAll(Arrays.asList(ASTUtils.getAnnotationsMetadata(annotationsOnType, doc)));
		
		// meta annotations
		annotationsOnType.stream()
			.flatMap(annotation -> collectAllEmbeddedAnnotations(annotation))
			.map(annotation -> annotation.resolveAnnotationBinding())
			.forEach(annotationBinding -> {
				Iterator<IAnnotationBinding> iterator = annotationHierarchies.iterator(annotationBinding.getAnnotationType());
				while (iterator.hasNext()) {
					IAnnotationBinding metaAnnotationBinding = iterator.next();
					AnnotationMetadata annotationsMetadata = ASTUtils.getAnnotationsMetadata(metaAnnotationBinding, doc);
					if (annotationsMetadata != null) {
						result.add(annotationsMetadata);
					}
				}
			});
		
		return result;
	}



	/**
	 * finds and collects all embedded annotations, so that they are all analyzed individually, e.g.
	 * @LoadBalancerClients({@LoadBalancerClient(value = "stores", configuration = StoresLoadBalancerClientConfiguration.class)})
	 */
	private static Stream<Annotation> collectAllEmbeddedAnnotations(Annotation annotation) {
		List<Annotation> allAnnotations = new ArrayList<>();
		
		annotation.accept(new ASTVisitor() {
			@Override
			public boolean visit(SingleMemberAnnotation node) {
				allAnnotations.add(node);
				return super.visit(node);
			}
			
			@Override
			public boolean visit(MarkerAnnotation node) {
				allAnnotations.add(node);
				return super.visit(node);
			}
			
			@Override
			public boolean visit(NormalAnnotation node) {
				allAnnotations.add(node);
				return super.visit(node);
			}
		});
		
		return allAnnotations.stream();
	}
	
	private static AnnotationMetadata createAnnotationMetadataFrom(Annotation annotation, TextDocument doc) {
		try {
			DocumentRegion region = ASTUtils.nodeRegion(doc, annotation);
			Range range = doc.toRange(region);
			Location location = new Location(doc.getUri(), range);

			IAnnotationBinding binding = annotation.resolveAnnotationBinding();
			return new AnnotationMetadata(binding.getName(), binding.getAnnotationType().getQualifiedName(), false, location, getAttributes(annotation, doc));
		}
		catch (BadLocationException e) {
			log.error("problem when identifying location of annotation", e);
		}
		
		return null;
	}
	
	public static Map<String, AnnotationAttributeValue[]> getAttributes(Annotation annotation, TextDocument doc) throws BadLocationException {
		Map<String, AnnotationAttributeValue[]> result = new LinkedHashMap<>();
/*
		IAnnotationBinding t = annotation.resolveAnnotationBinding();
		IMemberValuePairBinding[] pairs = t.getDeclaredMemberValuePairs();
		for (IMemberValuePairBinding pair : pairs) {
			MemberValuePairAndType values = ASTUtils.getValuesFromValuePair(pair);
			if (values != null) {
				AnnotationAttributeValue[] attributeValue = Arrays.stream(values.values)
					.map(value -> new AnnotationAttributeValue(value, null))
					.toArray(AnnotationAttributeValue[]::new);
				
				result.put(pair.getName(), attributeValue);
			}
		}
*/
		
		if (annotation.isSingleMemberAnnotation()) {
			Expression value = ((SingleMemberAnnotation) annotation).getValue();
			AnnotationAttributeValue[] attributeValues = getAnnotationAttributeValues(value, doc);
			result.put("value", attributeValues);

		} else if (annotation.isNormalAnnotation()) {

			@SuppressWarnings("unchecked")
			List<MemberValuePair> attributes = ((NormalAnnotation) annotation).values();
			for (MemberValuePair pair : attributes) {
				
				SimpleName attributeName = pair.getName();
				Expression attributeValue = pair.getValue();
				
				AnnotationAttributeValue[] attributeValues = getAnnotationAttributeValues(attributeValue, doc);
				result.put(attributeName.toString(), attributeValues);
			}
		}

		return result;
	}
	
	private static Map<String, AnnotationAttributeValue[]> getAttributes(IAnnotationBinding metaAnnotationBinding) {
		Map<String, AnnotationAttributeValue[]> result = new LinkedHashMap<>();

		IMemberValuePairBinding[] pairs = metaAnnotationBinding.getDeclaredMemberValuePairs();
		if (pairs != null) {
			for (IMemberValuePairBinding pair : pairs) {
				MemberValuePairAndType values = ASTUtils.getValuesFromValuePair(pair);
				if (values != null) {
					result.put(pair.getName(), Arrays.stream(values.values).map(value -> new AnnotationAttributeValue(value, (Location)null)).toArray(AnnotationAttributeValue[]::new));
				}
			}
		}
		
		return result;
	}
	
	private static AnnotationAttributeValue[] getAnnotationAttributeValues(Expression expression, TextDocument doc) throws BadLocationException {
		if (expression instanceof ArrayInitializer) {
			ArrayInitializer arrayInitializer = (ArrayInitializer) expression;
			List<?> expressions = arrayInitializer.expressions();
			
			AnnotationAttributeValue[] result = new AnnotationAttributeValue[expressions.size()];
			for (int i = 0; i < result.length; i++) {
				Expression ex = (Expression) expressions.get(i);
				result[i] = convertExpressionInto(ex, doc);
			}
			
			return result;
		}
		else {
			return new AnnotationAttributeValue[] {convertExpressionInto(expression, doc)};
		}
		
//		Object constantExpressionValue = attributeValue.resolveConstantExpressionValue();
	}
	
	private static AnnotationAttributeValue convertExpressionInto(Expression expression, TextDocument doc) throws BadLocationException {
		if (expression instanceof StringLiteral) {
			StringLiteral stringLiteral = (StringLiteral) expression;
			String literalValue = ASTUtils.getLiteralValue(stringLiteral);
			
			DocumentRegion region = ASTUtils.nodeRegion(doc, stringLiteral);
			Range range = doc.toRange(region);
			Location location = new Location(doc.getUri(), range);
			
			return new AnnotationAttributeValue(literalValue, location);
		}
		else if (expression instanceof TypeLiteral) {
			TypeLiteral type = (TypeLiteral) expression;
			
			DocumentRegion region = ASTUtils.nodeRegion(doc, type);
			Range range = doc.toRange(region);
			Location location = new Location(doc.getUri(), range);

			return new AnnotationAttributeValue(type.getType().resolveBinding().getQualifiedName(), location);
		}
		else {
			DocumentRegion region = ASTUtils.nodeRegion(doc, expression);
			Range range = doc.toRange(region);
			Location location = new Location(doc.getUri(), range);
			
			// resolves concatenated values and constant references; falls back to the raw source
			// text so that non-constant expressions at least show up in the index
			String value = getExpressionValueAsString(expression);
			
			return new AnnotationAttributeValue(value != null ? value : expression.toString(), location);
		}
	}
	
	public static ASTNode getNearestAnnotationParent(ASTNode node) {
		while (node != null && !(node instanceof Annotation)) {
			node = node.getParent();
		}
		return node;
	}
	
	public static MemberValuePairAndType getValuesFromValuePair(IMemberValuePairBinding valuePair) {
		if (valuePair != null) {
			Object value = valuePair.getValue();
			
			MemberValuePairAndType result = new MemberValuePairAndType();

			if (value instanceof Object[]) {
				Object[] values = (Object[]) value;
				result.values = new String[values.length];
				for (int k = 0; k < values.length; k++) {
					
					Object v = values[k];
					if (v instanceof IVariableBinding) {
						IVariableBinding varBinding = (IVariableBinding) v;
						result.values[k] = varBinding.getName();
						
						ITypeBinding klass = varBinding.getDeclaringClass();
						if (klass != null) {
							result.dereferencedType = klass;
						}

					}
					else if (v instanceof String) {
						result.values[k] = (String) v;
					}
					else if (v instanceof ITypeBinding) {
						result.values[k] = ((ITypeBinding) v).getQualifiedName();
					}
					else if (v != null) {
						result.values[k] = v.toString();
					}
				}
				return result;
			}
			else if (value instanceof String[]) {
				result.values = (String[]) value;
				return result;
			}
			else if (value != null) {
				result.values = new String[] {value.toString()};
				return result;
			}
		}
		return null;
	}
	
	public static class MemberValuePairAndType {
		public String[] values;
		public ITypeBinding dereferencedType;
	}
	
	public static String getMethodSignature(MethodDeclaration method, boolean fullyQualifiedTypeNames) {
		IMethodBinding binding = method.resolveBinding();
		if (binding == null) {
			return null;
		}

		StringBuilder result = new StringBuilder();

		// class name
		String className = fullyQualifiedTypeNames ? binding.getDeclaringClass().getBinaryName() : binding.getDeclaringClass().getName();
		result.append(className);
		result.append('.');

		// method name
		String methodName = binding.getName();
		result.append(methodName);
		
		// params
		result.append('(');
		
		ITypeBinding[] parameterTypes = binding.getParameterTypes();
		String[] parameterTypeNames = new String[parameterTypes.length];

		for (int i = 0; i < parameterTypes.length; i++) {
			parameterTypeNames[i] = fullyQualifiedTypeNames ? parameterTypes[i].getBinaryName() : parameterTypes[i].getName();
		}
		result.append(String.join(", ", parameterTypeNames));

		result.append(") : ");
		
		// return type
		String returnTypeName = fullyQualifiedTypeNames ? binding.getReturnType().getBinaryName() : binding.getReturnType().getName();
		result.append(returnTypeName);
		
		return result.toString();
	}

}
