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
package org.springframework.ide.vscode.boot.java.utils;

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.ide.vscode.commons.java.IJavaProject;

/**
 * Glob patterns for the source files that are left out of indexing and validation, typically
 * build output and generated sources.
 *
 * <p>Patterns are matched against the path of a file relative to the root of its project, with
 * {@code /} as separator (files outside of the project root are matched by their absolute path).
 * A pattern that matches a folder excludes everything inside of it. Supported glob syntax:
 * {@code *} (any characters except {@code /}), {@code **} (any characters, including {@code /}),
 * {@code ?} (a single character except {@code /}), and {@code {a,b}} (alternatives).
 * Matching is case-sensitive.</p>
 *
 * @author Martin Lippert
 */
public class ExcludedSourcePaths {

	public static final ExcludedSourcePaths NONE = new ExcludedSourcePaths(List.of());

	/** The typical build output folders and any folder that has "generated" in its name */
	public static final ExcludedSourcePaths DEFAULT = new ExcludedSourcePaths(List.of("target/**", "build/**", "out/**", "**/*generated*/**"));

	private final List<Pattern> matchers;

	public ExcludedSourcePaths(List<String> patterns) {
		this.matchers = patterns.stream()
				.map(String::trim)
				.filter(p -> !p.isEmpty())
				.map(ExcludedSourcePaths::toRegex)
				.toList();
	}

	public boolean isEmpty() {
		return matchers.isEmpty();
	}

	/** @param docUri the URI of the document, anything that is not a file URI is never excluded */
	public boolean matches(IJavaProject project, String docUri) {
		if (matchers.isEmpty()) {
			return false;
		}
		try {
			return matches(project, Path.of(URI.create(docUri)));
		}
		catch (RuntimeException e) {
			return false;
		}
	}

	public boolean matches(IJavaProject project, Path file) {
		if (matchers.isEmpty()) {
			return false;
		}

		Path absolute = file.toAbsolutePath().normalize();
		Path relative = absolute;

		URI location = project != null ? project.getLocationUri() : null;
		if (location != null) {
			try {
				Path root = Path.of(location).toAbsolutePath().normalize();
				if (absolute.startsWith(root)) {
					relative = root.relativize(absolute);
				}
			}
			catch (RuntimeException e) {
				// not a file location, match the absolute path
			}
		}

		return matches(relative.toString().replace(File.separatorChar, '/'));
	}

	boolean matches(String path) {
		while (path.startsWith("/")) {
			path = path.substring(1);
		}

		// this runs for every file of a project, so it is a plain loop
		for (Pattern matcher : matchers) {
			if (matcher.matcher(path).matches()) {
				return true;
			}
		}
		return false;
	}

	private static Pattern toRegex(String glob) {
		StringBuilder regex = new StringBuilder("(?:");
		int braces = 0;

		for (int i = 0; i < glob.length(); i++) {
			char c = glob.charAt(i);
			switch (c) {
			case '*':
				if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
					i++;
					if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
						// "**/" also matches no folder at all
						i++;
						regex.append("(?:.*/)?");
					}
					else {
						regex.append(".*");
					}
				}
				else {
					regex.append("[^/]*");
				}
				break;
			case '?':
				regex.append("[^/]");
				break;
			case '{':
				braces++;
				regex.append("(?:");
				break;
			case '}':
				if (braces > 0) {
					braces--;
					regex.append(')');
				}
				else {
					regex.append("\\}");
				}
				break;
			case ',':
				regex.append(braces > 0 ? "|" : ",");
				break;
			case '\\':
				if (i + 1 < glob.length()) {
					regex.append(Pattern.quote(String.valueOf(glob.charAt(++i))));
				}
				break;
			default:
				regex.append(Pattern.quote(String.valueOf(c)));
			}
		}

		while (braces-- > 0) {
			regex.append(')');
		}
		// a pattern that matches a folder excludes everything inside of it
		regex.append(")(?:/.*)?");
		return Pattern.compile(regex.toString());
	}

}
