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
package org.springframework.ide.vscode.boot.kotlin.bindings;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntax;

/**
 * The classes declared in the Kotlin source files of a project, by their JVM names. The files of
 * a project refer to each other's classes, so this is what a class written in Kotlin is looked up
 * in, before the classpath is asked.
 * <p>
 * An index can fall back to another one for what is not declared in its own files: the index of
 * the Kotlin sources of a project falls back to the one of the Kotlin sources of the modules the
 * project depends on, so its own classes come first.
 *
 * @author Martin Lippert
 */
public class KotlinDeclarationIndex {

	/** what is looked up when the files of this index do not declare it, null if there is nothing to fall back to */
	private final KotlinDeclarationIndex fallback;

	private final Map<String, KotlinSourceClass> classesByBinaryName = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> binaryNamesByFile = new ConcurrentHashMap<>();

	private final Map<String, TopLevelConstant> topLevelConstants = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> topLevelConstantsByFile = new ConcurrentHashMap<>();

	/** a {@code const val} on the top level of a file, which is where it needs to be evaluated */
	public record TopLevelConstant(KotlinSyntax.File file, KotlinSyntax.Constant constant) {
	}

	public KotlinDeclarationIndex() {
		this(null);
	}

	/**
	 * @param fallback what classes and constants are looked up in when the files of this index do
	 *        not declare them, null if there is nothing to fall back to
	 */
	public KotlinDeclarationIndex(KotlinDeclarationIndex fallback) {
		this.fallback = fallback;
	}

	/** records the classes of the file, replacing what was recorded for the file before */
	public void put(String fileKey, KotlinSyntax.File file) {
		remove(fileKey);

		Set<String> names = new HashSet<>();
		for (KotlinSyntax.ClassDeclaration declaration : file.classes()) {
			add(KotlinSourceClass.topLevel(file, declaration), names);
		}
		binaryNamesByFile.put(fileKey, names);

		Set<String> constantKeys = new HashSet<>();
		for (KotlinSyntax.Constant constant : file.constants()) {
			String key = constantKey(file.packageName(), constant.name());
			topLevelConstants.put(key, new TopLevelConstant(file, constant));
			constantKeys.add(key);
		}
		topLevelConstantsByFile.put(fileKey, constantKeys);
	}

	private static String constantKey(String packageName, String name) {
		return packageName.isEmpty() ? name : packageName + "." + name;
	}

	/** @return null if there is no such constant on the top level of a file in the package */
	public TopLevelConstant findTopLevelConstant(String packageName, String name) {
		TopLevelConstant constant = topLevelConstants.get(constantKey(packageName, name));
		return constant == null && fallback != null ? fallback.findTopLevelConstant(packageName, name) : constant;
	}

	private void add(KotlinSourceClass source, Set<String> names) {
		classesByBinaryName.put(source.binaryName(), source);
		names.add(source.binaryName());
		for (KotlinSyntax.ClassDeclaration nested : source.declaration().nestedClasses()) {
			add(source.nested(nested), names);
		}
	}

	/**
	 * forgets what was recorded for the file, in this index only (not in the one it falls back to)
	 *
	 * @return whether anything was recorded for the file
	 */
	public boolean remove(String fileKey) {
		Set<String> names = binaryNamesByFile.remove(fileKey);
		if (names != null) {
			names.forEach(classesByBinaryName::remove);
		}

		Set<String> constantKeys = topLevelConstantsByFile.remove(fileKey);
		if (constantKeys != null) {
			constantKeys.forEach(topLevelConstants::remove);
		}

		return names != null || constantKeys != null;
	}

	/** @return the class, from the files of this index or else from the index it falls back to, null if there is no such class */
	public KotlinSourceClass find(String binaryName) {
		KotlinSourceClass found = classesByBinaryName.get(binaryName);
		return found == null && fallback != null ? fallback.find(binaryName) : found;
	}

	/** the classes declared in the files of this index, not the ones of the index it falls back to */
	public List<KotlinSourceClass> all() {
		return new ArrayList<>(classesByBinaryName.values());
	}

}
