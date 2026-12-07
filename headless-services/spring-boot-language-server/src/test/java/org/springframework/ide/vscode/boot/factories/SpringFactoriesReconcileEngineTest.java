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
package org.springframework.ide.vscode.boot.factories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ide.vscode.boot.app.BootJavaConfig;
import org.springframework.ide.vscode.boot.java.Boot3JavaProblemType;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.reconcile.BasicProblemCollector;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ProblemCategory.Toggle.Option;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ReconcileProblem;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.util.text.LanguageId;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

/**
 * @author Patrick Baumgartner
 */
@ExtendWith(MockitoExtension.class)
class SpringFactoriesReconcileEngineTest {

	@Mock JavaProjectFinder projectFinder;
	@Mock BootJavaConfig config;
	@Mock IJavaProject project;
	@Mock IClasspath classpath;

	@BeforeEach
	void setup() {
		when(projectFinder.find(any())).thenReturn(Optional.of(project));
		when(project.getClasspath()).thenReturn(classpath);
		when(config.getProblemApplicability(Boot3JavaProblemType.FACTORIES_KEY_NOT_SUPPORTED)).thenReturn(Option.AUTO);
	}

	@Test
	void enableAutoConfigurationIsReportedOnBoot3() {
		bootVersion("3.4.4");

		List<ReconcileProblem> problems = reconcile(
				"org.springframework.boot.autoconfigure.EnableAutoConfiguration=com.example.LegacyAutoConfiguration\n");

		assertThat(problems).hasSize(1);
		assertThat(problems.get(0).getCode()).isEqualTo("FACTORIES_KEY_NOT_SUPPORTED");
	}

	@Test
	void oldEnvironmentPostProcessorKeyIsIgnoredBeforeBoot42() {
		bootVersion("4.1.3");

		List<ReconcileProblem> problems = reconcile(
				"org.springframework.boot.env.EnvironmentPostProcessor=com.example.LegacyEnvironmentPostProcessor\n");

		assertThat(problems).isEmpty();
	}

	@Test
	void oldEnvironmentPostProcessorKeyIsReportedOnBoot42() {
		bootVersion("4.2.0");

		List<ReconcileProblem> problems = reconcile(
				"org.springframework.boot.env.EnvironmentPostProcessor=com.example.LegacyEnvironmentPostProcessor\n");

		assertThat(problems).hasSize(1);
		assertThat(problems.get(0).getCode()).isEqualTo("FACTORIES_KEY_NOT_SUPPORTED");
		assertThat(problems.get(0).getMessage()).contains("org.springframework.boot.EnvironmentPostProcessor");
	}

	private void bootVersion(String version) {
		when(classpath.findBinaryLibraryByName("spring-boot"))
				.thenReturn(Optional.of(CPE.binary("/repo/spring-boot-" + version + ".jar")));
	}

	private List<ReconcileProblem> reconcile(String content) {
		List<ReconcileProblem> problems = new ArrayList<>();
		var document = new TextDocument("file:///project/META-INF/spring.factories", LanguageId.SPRING_FACTORIES, 0, content);
		new SpringFactoriesReconcileEngine(projectFinder, config).reconcile(document, new BasicProblemCollector(problems));
		return problems;
	}
}
