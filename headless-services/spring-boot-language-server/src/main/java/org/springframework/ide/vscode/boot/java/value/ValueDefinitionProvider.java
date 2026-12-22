/*******************************************************************************
 * Copyright (c) 2023, 2026 VMware, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     VMware, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.value;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.app.BootJavaConfig;
import org.springframework.ide.vscode.boot.app.FeatureFlag;
import org.springframework.ide.vscode.boot.java.IJavaLocationLinksProvider;
import org.springframework.ide.vscode.boot.java.utils.ASTUtils;
import org.springframework.ide.vscode.boot.properties.BootPropertiesLanguageServerComponents;
import org.springframework.ide.vscode.commons.java.IClasspathUtil;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.yaml.snakeyaml.nodes.Node;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableList.Builder;

public class ValueDefinitionProvider implements IJavaLocationLinksProvider {
	
	private static final Logger log = LoggerFactory.getLogger(ValueDefinitionProvider.class);
	
	private final BootJavaConfig config;

	public ValueDefinitionProvider(BootJavaConfig config) {
		this.config = config;
	}
	
	@Override
	public List<LocationLink> getLocationLinks(CancelChecker cancelToken, IJavaProject project,
			TextDocumentIdentifier docId, CompilationUnit cu, ASTNode n, int offset) {

		// both kinds of navigation can be turned off separately
		Optional<PropertyReference> propertyReference = PropertyReference.findAt(n, offset);
		if (propertyReference.isPresent()) {
			return config.isFeatureEnabled(FeatureFlag.PROPERTY_KEY_NAVIGATION)
					? getDefinitionForProperty(project, cu, propertyReference.get())
					: Collections.emptyList();
		}

		Expression valueNode = ASTUtils.getValueExpressionAt(n);
		String value = ASTUtils.getExpressionValueAsString(valueNode);
		if (value != null && value.startsWith("classpath") && config.isFeatureEnabled(FeatureFlag.CLASSPATH_RESOURCE_NAVIGATION)) {
			return getDefinitionForClasspathResource(project, cu, valueNode, value);
		}
		return Collections.emptyList();
	}

	private List<LocationLink> getDefinitionForProperty(IJavaProject project, CompilationUnit cu, PropertyReference reference) {
		Builder<LocationLink> builder = ImmutableList.builder();
		Map<Location, Range> targetRanges = new HashMap<>();
		Range originRange = toRange(cu, reference.region().getStart(), reference.region().getLength());

		for (Location location : findValueReferences(project, reference.key(), targetRanges)) {
			builder.add(new LocationLink(location.getUri(), targetRanges.get(location), location.getRange(), originRange));
		}
		return builder.build();
	}

	private static Range toRange(CompilationUnit cu, int start, int length) {
		int end = start + length;
		return new Range(new Position(cu.getLineNumber(start) - 1, cu.getColumnNumber(start)),
				new Position(cu.getLineNumber(end) - 1, cu.getColumnNumber(end)));
	}

	private List<Location> findValueReferences(IJavaProject project, String propertyKey, Map<Location, Range> targetRanges) {
		Builder<Location> links = ImmutableList.builder();
		IClasspathUtil.getClasspathResourcesFullPaths(project.getClasspath()).forEach(path -> {
			if (ValuePropertyReferencesProvider.isPropertiesFile(path)) {
				String filePath = path.toString();
				if (filePath.endsWith(BootPropertiesLanguageServerComponents.PROPERTIES)) {
					links.addAll(ValuePropertyReferencesProvider.findReferencesInPropertiesFile(path.toFile(), propertyKey, (pair, doc) -> {
						try {
							int line = doc.getLineOfOffset(pair.getValue().getOffset());
							int startInLine = pair.getValue().getOffset() - doc.getLineOffset(line);
							int endInLine = startInLine + (pair.getValue().getLength());
				
							Position start = new Position();
							start.setLine(line);
							start.setCharacter(startInLine);
				
							Position end = new Position();
							end.setLine(line);
							end.setCharacter(endInLine);
				
							Range range = new Range();
							range.setStart(start);
							range.setEnd(end);
							
							Location location = new Location(path.toUri().toASCIIString(), range);
							
							targetRanges.put(location, doc.toRange(pair.getOffset(), pair.getLength()));
							
							return Optional.of(location);
						} catch (Exception e) {
							log.error("", e);
							return Optional.empty();
						}
					}));
				} else {
					for (String yml : BootPropertiesLanguageServerComponents.YML) {
						if (filePath.endsWith(yml)) {
							links.addAll(ValuePropertyReferencesProvider.findReferencesInYMLFile(path.toFile(), propertyKey, nodeTuple -> {
								// property key node is found. Get the value node
								Node valueNode = nodeTuple.getValueNode();
								Position valueStart = new Position();
								valueStart.setLine(valueNode.getStartMark().getLine());
								valueStart.setCharacter(valueNode.getStartMark().getColumn());

								Position valueEnd = new Position();
								valueEnd.setLine(valueNode.getEndMark().getLine());
								valueEnd.setCharacter(valueNode.getEndMark().getColumn());

								Range range = new Range();
								range.setStart(valueStart);
								range.setEnd(valueEnd);

								Location location = new Location(path.toUri().toASCIIString(), new Range(valueStart, valueEnd));
								
								Position keyStart = new Position(nodeTuple.getKeyNode().getStartMark().getLine(), nodeTuple.getKeyNode().getStartMark().getColumn());
								
								targetRanges.put(location, new Range(keyStart, valueEnd));
								return Optional.of(location);
							}));
						}
					}
				}
			}
		});
		return links.build();
	}
	
	private List<LocationLink> getDefinitionForClasspathResource(IJavaProject project, CompilationUnit cu, Expression valueNode, String literalValue) {
		literalValue = literalValue.substring("classpath:".length());
		
		List<LocationLink> result = new ArrayList<>();
		
		for (Path resource : findResources(project, literalValue)) {
			String uri = resource.toUri().toASCIIString();
			
			Range nodeRange = toRange(cu, valueNode.getStartPosition(), valueNode.getLength());

			LocationLink locationLink = new LocationLink(uri,
					new Range(new Position(0, 0), new Position(0, 0)), new Range(new Position(0, 0), new Position(0, 0)),
					nodeRange);
			
			result.add(locationLink);
		}
		
		return result;
	}
	
	private Path[] findResources(IJavaProject project, String resource) {
		return IClasspathUtil.getClasspathResourcesFullPaths(project.getClasspath())
			.filter(path -> path.toString().endsWith(resource))
			.toArray(Path[]::new);
	}

}
