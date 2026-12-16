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
package org.springframework.ide.vscode.boot.java.livehover.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.livehover.v2.ProcessType;
import org.springframework.ide.vscode.boot.java.livehover.v2.SpringProcessLiveData;
import org.springframework.ide.vscode.boot.java.livehover.v2.SpringProcessLiveDataExtractorOverJMX;

/**
 * The JMX connector only accepts live data that is non-null and has beans, everything else
 * makes it throw so that the connector service retries. These tests make sure that data of
 * apps that are not fully started yet keeps leading to retries, while contexts without content
 * (e.g. 'bootstrap') don't prevent live data from being read.
 *
 * @author Martin Lippert
 */
public class LiveDataOverJmxRetryTest {

	private static final Map<String, Object> BEAN = Map.of("aliases", List.of(), "scope", "singleton",
			"type", "org.test.MyBean", "dependencies", List.of());

	private static final Map<String, Object> MAPPINGS = Map.of("dispatcherServlets", Map.of("dispatcherServlet", List.of(
			Map.of("predicate", "{GET [/hello]}", "handler", "org.test.HelloController#hello()", "details", Map.of(
					"handlerMethod", Map.of("className", "org.test.HelloController", "name", "hello", "descriptor", "()Ljava/lang/String;"),
					"requestMappingConditions", Map.of("methods", List.of("GET"), "patterns", List.of("/hello")))))));

	private SpringProcessLiveData retrieve(Map<String, Object> beansResult, Map<String, Object> mappingsResult) throws Exception {
		ObjectName beansName = new ObjectName("org.springframework.boot:type=Endpoint,name=Beans");
		ObjectName mappingsName = new ObjectName("org.springframework.boot:type=Endpoint,name=Mappings");

		MBeanServerConnection connection = mock(MBeanServerConnection.class);
		when(connection.queryNames(any(), any())).thenReturn(Set.of(beansName));
		when(connection.invoke(eq(beansName), eq("beans"), (Object[]) isNull(), (String[]) isNull())).thenReturn(beansResult);
		when(connection.invoke(eq(mappingsName), eq("mappings"), (Object[]) isNull(), (String[]) isNull())).thenReturn(mappingsResult);

		JMXConnector connector = mock(JMXConnector.class);
		when(connector.getMBeanServerConnection()).thenReturn(connection);

		return new SpringProcessLiveDataExtractorOverJMX().retrieveLiveData(ProcessType.LOCAL, connector, "123", "demo",
				"http", "localhost", null, "8080", null);
	}

	private static boolean hasBeans(SpringProcessLiveData data) {
		return data != null && data.getBeans() != null && !data.getBeans().isEmpty();
	}

	@Test
	void fullyStartedAppWithBootstrapContextIsAccepted() throws Exception {
		SpringProcessLiveData data = retrieve(
				Map.of("contexts", Map.of("bootstrap", Map.of("beans", Map.of("b1", BEAN)), "demo-1", Map.of("beans", Map.of("b2", BEAN)))),
				Map.of("contexts", Map.of("bootstrap", Map.of(), "demo-1", Map.of("mappings", MAPPINGS))));

		assertTrue(hasBeans(data));
		assertEquals(1, data.getRequestMappings().length);
	}

	@Test
	void webContextNotInitializedYetKeepsRetrying() throws Exception {
		// beans are there, but none of the contexts has request mappings yet
		SpringProcessLiveData data = retrieve(
				Map.of("contexts", Map.of("bootstrap", Map.of("beans", Map.of("b1", BEAN)), "demo-1", Map.of("beans", Map.of("b2", BEAN)))),
				Map.of("contexts", Map.of("bootstrap", Map.of(), "demo-1", Map.of())));

		assertNull(data, "null data makes the connector throw and retry");
	}

	@Test
	void springContextNotAroundYetKeepsRetrying() throws Exception {
		SpringProcessLiveData data = retrieve(Map.of("contexts", Map.of()), Map.of("contexts", Map.of()));

		assertNotNull(data);
		assertTrue(!hasBeans(data), "no beans makes the connector throw and retry");
	}

	@Test
	void contextsWithoutBeansKeepRetrying() throws Exception {
		SpringProcessLiveData data = retrieve(
				Map.of("contexts", Map.of("bootstrap", Map.of(), "demo-1", Map.of())),
				Map.of("contexts", Map.of("bootstrap", Map.of(), "demo-1", Map.of())));

		assertTrue(!hasBeans(data), "no beans (or no data) makes the connector throw and retry");
	}

}
