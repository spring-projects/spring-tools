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
package org.springframework.ide.vscode.boot.java.placeholder;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.embedded.lang.EmbeddedLanguageSnippet;
import org.springframework.ide.vscode.boot.java.utils.CompilationUnitCache;
import org.springframework.ide.vscode.commons.maven.java.MavenJavaProject;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;

public class AnnotationParamPlaceholderExtractorTest {

	private final ProjectsHarness projects = ProjectsHarness.INSTANCE;

	private MavenJavaProject project;

	@BeforeEach
	void setup() throws Exception {
		project = projects.mavenProjectAlreadyBuilt("test-spel-annotations");
	}

	private List<String> extract(String source) throws Exception {
		String uri = Paths.get(project.getLocationUri()).resolve("src/main/java/org/test/A.java").toUri().toASCIIString();
		CompilationUnit cu = CompilationUnitCache.parse2(source.toCharArray(), uri, "A.java", project);
		assertThat(cu).isNotNull();

		List<String> snippets = new ArrayList<>();
		cu.accept(new ASTVisitor() {
			@Override
			public boolean visit(SingleMemberAnnotation node) {
				Arrays.stream(AnnotationParamPlaceholderExtractor.PLACEHOLDER_EXTRACTORS)
						.flatMap(extractor -> extractor.getValueSnippets(node).stream())
						.map(EmbeddedLanguageSnippet::getText)
						.forEach(snippets::add);
				return super.visit(node);
			}

			@Override
			public boolean visit(NormalAnnotation node) {
				Arrays.stream(AnnotationParamPlaceholderExtractor.PLACEHOLDER_EXTRACTORS)
						.flatMap(extractor -> extractor.getValueSnippets(node).stream())
						.map(EmbeddedLanguageSnippet::getText)
						.forEach(snippets::add);
				return super.visit(node);
			}
		});
		return snippets;
	}

	@Test
	void defaultValue() throws Exception {
		assertThat(extract("""
				package org.test;

				import org.springframework.boot.context.properties.bind.DefaultValue;

				public class A {
					A(@DefaultValue("${single}") String value, @DefaultValue(value = {"${array}", "plain"}) String[] values) {}
				}
				""")).containsExactlyInAnyOrder("${single}", "${array}", "plain");
	}

	@Test
	void messagingListenerAttributes() throws Exception {
		assertThat(extract("""
				package org.test;

				import org.springframework.amqp.client.annotation.AmqpListener;
				import org.springframework.amqp.rabbit.annotation.RabbitListener;
				import org.springframework.kafka.annotation.KafkaListener;

				class A {
					@AmqpListener(addresses = "${listener.address}", adviceChain = "${listener.advice}")
					void amqp(String message) {}

					@RabbitListener(batchSize = "${listener.batchSize}", batchReceiveTimeout = "${listener.batchReceiveTimeout}", batch = "${listener.batch}")
					void rabbit(String message) {}

					@KafkaListener(ackMode = "${listener.ackMode}", batch = "${listener.batch}")
					void kafka(String message) {}
				}
				""")).containsExactlyInAnyOrder("${listener.address}", "${listener.batchSize}", "${listener.batchReceiveTimeout}", "${listener.ackMode}");
	}

}
