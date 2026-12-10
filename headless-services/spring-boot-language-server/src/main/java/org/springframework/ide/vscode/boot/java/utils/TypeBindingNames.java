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

import org.eclipse.jdt.core.dom.ITypeBinding;

/**
 * Computes type names from JDT type bindings in the format produced by
 * {@code java.lang.reflect.Method#toGenericString()} / {@code Type#getTypeName()}:
 * member types are separated by '$', arrays are suffixed with '[]' and type arguments are
 * written as {@code <A,B>} (no spaces).
 * <p>
 * {@link ITypeBinding#getQualifiedName()} uses '.' for member types, while
 * {@link ITypeBinding#getBinaryName()} may be {@code null}, is wrong for type variables
 * and uses JVM descriptors for arrays and primitives.
 *
 * @author Alex Boyko
 */
public class TypeBindingNames {

	private TypeBindingNames() {
	}

	/**
	 * @return reflection style name of the type including type arguments, or {@code null} if the binding is {@code null}
	 */
	public static String getRuntimeName(ITypeBinding t) {
		return getRuntimeName(t, true);
	}

	/**
	 * @return same as {@link #getRuntimeName(ITypeBinding)} but without any type arguments. Type variables keep their name.
	 */
	public static String getErasedRuntimeName(ITypeBinding t) {
		return getRuntimeName(t, false);
	}

	private static String getRuntimeName(ITypeBinding t, boolean typeArguments) {
		if (t == null) {
			return null;
		}
		if (t.isArray()) {
			return getRuntimeName(t.getElementType(), typeArguments) + "[]".repeat(t.getDimensions());
		}
		if (t.isCapture() && t.getWildcard() != null) {
			t = t.getWildcard();
		}
		if (t.isWildcardType()) {
			ITypeBinding bound = t.getBound();
			if (bound == null) {
				return typeArguments ? "?" : Object.class.getName();
			}
			if (!typeArguments) {
				return t.isUpperbound() ? getRuntimeName(bound, false) : Object.class.getName();
			}
			return (t.isUpperbound() ? "? extends " : "? super ") + getRuntimeName(bound, true);
		}
		if (t.isPrimitive() || t.isTypeVariable() || t.isCapture()) {
			return t.getName();
		}

		ITypeBinding declaring = t.getDeclaringClass();
		String name;
		if (t.isMember() && declaring != null) {
			// '$' is a legal identifier character, so only join real nesting levels
			name = getRuntimeName(declaring, typeArguments && !declaring.isGenericType()) + "$" + t.getErasure().getName();
		} else {
			name = t.getErasure().getQualifiedName();
		}
		if (typeArguments && t.isParameterizedType()) {
			StringBuilder sb = new StringBuilder(name).append('<');
			ITypeBinding[] args = t.getTypeArguments();
			for (int i = 0; i < args.length; i++) {
				if (i > 0) {
					sb.append(',');
				}
				sb.append(getRuntimeName(args[i], true));
			}
			name = sb.append('>').toString();
		}
		return name;
	}

}
