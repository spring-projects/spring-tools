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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.livehover.v2.LiveBeansModel;
import org.springframework.ide.vscode.boot.java.livehover.v2.LiveConditional;
import org.springframework.ide.vscode.boot.java.livehover.v2.LiveConditionalParser;
import org.springframework.ide.vscode.boot.java.livehover.v2.LiveRequestMapping;
import org.springframework.ide.vscode.boot.java.livehover.v2.LiveRequestMappingBoot2xParser;

/**
 * Contexts without content (e.g. the 'bootstrap' context of spring-cloud-starter-bootstrap)
 * are serialized as empty objects when read via JMX.
 *
 * @author Martin Lippert
 */
public class LiveDataEmptyContextTest {

	@Test
	void requestMappingsParserSkipsContextWithoutMappings() {
		String json = """
			{
			  "contexts": {
			    "bootstrap": {},
			    "demo-1": {
			      "mappings": {
			        "dispatcherServlets": {
			          "dispatcherServlet": [
			            {
			              "predicate": "{GET [/hello]}",
			              "handler": "org.test.HelloController#hello()",
			              "details": {
			                "handlerMethod": {
			                  "className": "org.test.HelloController",
			                  "name": "hello",
			                  "descriptor": "()Ljava/lang/String;"
			                },
			                "requestMappingConditions": {
			                  "consumes": [], "headers": [], "methods": ["GET"], "params": [], "patterns": ["/hello"], "produces": []
			                }
			              }
			            }
			          ]
			        }
			      },
			      "parentId": "bootstrap"
			    }
			  }
			}
			""";

		LiveRequestMapping[] mappings = LiveRequestMappingBoot2xParser.parse(new JSONObject(json));
		assertEquals(1, mappings.length);
		assertEquals("hello", mappings[0].getMethodName());
	}

	@Test
	void beansParserSkipsContextWithoutBeans() {
		String json = """
			{
			  "contexts": {
			    "bootstrap": {},
			    "demo-1": {
			      "beans": {
			        "myBean": { "aliases": [], "scope": "singleton", "type": "org.test.MyBean", "resource": null, "dependencies": [] }
			      },
			      "parentId": "bootstrap"
			    }
			  }
			}
			""";

		LiveBeansModel model = LiveBeansModel.parse(json);
		assertNotNull(model);
		assertEquals(1, model.getBeanNames().size());
	}

	@Test
	void conditionalsParserUsesAllContexts() {
		String json = """
			{
			  "contexts": {
			    "bootstrap": {},
			    "demo-1": {
			      "positiveMatches": {
			        "MyConfig#myBean": [
			          { "condition": "OnClassCondition", "message": "@ConditionalOnClass found required class" }
			        ]
			      },
			      "negativeMatches": {
			        "MyOtherConfig": {
			          "notMatched": [
			            { "condition": "OnClassCondition", "message": "@ConditionalOnClass did not find required class" }
			          ],
			          "matched": []
			        }
			      },
			      "parentId": "bootstrap"
			    }
			  }
			}
			""";

		LiveConditional[] conditionals = LiveConditionalParser.parse(json, "123", "demo");
		assertEquals(2, conditionals.length);
	}

	@Test
	void requestMappingWithoutMethodsAndPatternsInConditions() {
		String json = """
			{
			  "contexts": {
			    "demo-1": {
			      "mappings": {
			        "dispatcherServlets": {
			          "dispatcherServlet": [
			            {
			              "predicate": "{/hello}",
			              "handler": "org.test.HelloController#hello()",
			              "details": {
			                "handlerMethod": {
			                  "className": "org.test.HelloController",
			                  "name": "hello",
			                  "descriptor": "()Ljava/lang/String;"
			                },
			                "requestMappingConditions": {}
			              }
			            }
			          ]
			        }
			      }
			    }
			  }
			}
			""";

		LiveRequestMapping[] mappings = LiveRequestMappingBoot2xParser.parse(new JSONObject(json));
		assertEquals(1, mappings.length);
		assertArrayEquals(new String[0], mappings[0].getSplitPath());
		assertEquals(0, mappings[0].getRequestMethods().size());
		assertEquals("hello", mappings[0].getMethodName());
	}

	@Test
	void requestMappingsParserFailsIfNoContextHasMappingsYet() {
		// app is not fully started yet, so callers need to know to retry
		String json = """
			{
			  "contexts": {
			    "bootstrap": {},
			    "demo-1": { "parentId": "bootstrap" }
			  }
			}
			""";

		assertThrows(IllegalStateException.class, () -> LiveRequestMappingBoot2xParser.parse(new JSONObject(json)));
	}

	@Test
	void requestMappingsParserAcceptsNoContextsAtAll() {
		LiveRequestMapping[] mappings = LiveRequestMappingBoot2xParser.parse(new JSONObject("{\"contexts\": {}}"));
		assertEquals(0, mappings.length);
	}

	@Test
	void beansParserYieldsEmptyModelIfNoContextHasBeansYet() {
		// the JMX connector treats an empty beans model as "not ready yet" and retries
		LiveBeansModel model = LiveBeansModel.parse("{\"contexts\": {\"bootstrap\": {}, \"demo-1\": {}}}");
		assertEquals(true, model.isEmpty());
	}

}
