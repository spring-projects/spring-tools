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
package org.springframework.ide.vscode.boot.modulith;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.bootiful.BootLanguageServerTest;
import org.springframework.ide.vscode.boot.bootiful.IndexerTestConf;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.maven.java.MavenJavaProject;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class ModulithServiceTest {
	
	@Autowired private BootLanguageServerHarness harness;
	
	@Autowired private ModulithService modulithService;
	
	@Autowired private SpringSymbolIndex indexer;
	
	private ProjectsHarness projects = ProjectsHarness.INSTANCE;
	
	private MavenJavaProject jp;
	
	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);
		// Use project harness with a customizer to land the project in the 'temp' folder rather than 'target/test-classes' because Modulith will filter everything with 'target/test-classes' out :-\ 
		jp =  projects.mavenProject("spring-modulith-example-full", p -> {});
		harness.useProject(jp);
		
		String projectDir = jp.getLocationUri().toASCIIString();

		// trigger project creation
		harness.getProjectFinder().find(new TextDocumentIdentifier(projectDir)).get();

		CompletableFuture<Void> initProject = indexer.waitOperation();
		initProject.get(5, TimeUnit.SECONDS);
	}
	
	@AfterEach
	public void tearDown() {
		jp = null;
	}
	
	@Test
	void missingClassFilesCanBeReportedWithoutAnLspClient() throws Exception {
		IJavaProject unbuilt = mock(IJavaProject.class);
		when(unbuilt.getElementName()).thenReturn(jp.getElementName());
		when(unbuilt.getLocationUri()).thenReturn(jp.getLocationUri());
		when(unbuilt.getClasspath()).thenReturn(mock(IClasspath.class));

		var server = harness.getServer();
		var client = server.getClient();
		server.connect(null);
		try {
			assertTrue(modulithService.requestMetadata(unbuilt, Duration.ZERO).get(10, TimeUnit.SECONDS));
			assertEquals(ModulithMetadataProblem.noClassFiles(), modulithService.getProblem(unbuilt));
		} finally {
			server.connect(client);
		}
	}

    @Test
    void sanityTest() throws Exception {
    	assertTrue(modulithService.requestMetadata(jp, Duration.ZERO).get());
    	List<AppModule> modules = modulithService.getModulesData(jp).modules;
    	assertEquals(2, modules.size());

    	AppModule orderModule = modules.get(0);
    	assertEquals("order", orderModule.name());
    	assertEquals("org.example.order", orderModule.basePackage());
    	
//    	assertEquals(6, orderModule.namedInterfaces().size());
    	assertEquals(2, orderModule.namedInterfaces().size());

    	NamedInterface orderUnnamedInterface = orderModule.namedInterfaces().stream().filter(namedInterface -> namedInterface.getName().equals("<<UNNAMED>>")).findAny().get();
    	assertEquals(4, orderUnnamedInterface.getClasses().size());

    	NamedInterface orderSpiInterface = orderModule.namedInterfaces().stream().filter(namedInterface -> namedInterface.getName().equals("spi")).findAny().get();
    	assertEquals(2, orderSpiInterface.getClasses().size());

    	AppModule inventoryModule = modules.get(1);
    	assertEquals("inventory", inventoryModule.name());
    	assertEquals("org.example.inventory", inventoryModule.basePackage());

    	NamedInterface inventoryUnnamedInterface = inventoryModule.namedInterfaces().stream().filter(namedInterface -> namedInterface.getName().equals("<<UNNAMED>>")).findAny().get();
    	assertEquals(0, inventoryUnnamedInterface.getClasses().size());
    }


}
