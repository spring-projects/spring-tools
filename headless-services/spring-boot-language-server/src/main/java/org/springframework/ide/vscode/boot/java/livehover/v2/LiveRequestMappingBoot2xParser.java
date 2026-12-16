/*******************************************************************************
 * Copyright (c) 2018, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.livehover.v2;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

public class LiveRequestMappingBoot2xParser {

	public static LiveRequestMapping[] parse(JSONObject obj) {
		obj = obj.getJSONObject("contexts");
		List<LiveRequestMapping> result = new ArrayList<>();
		boolean mappingsFound = false;
		for (String contextId : obj.keySet()) {
			//Contains 3 different keys now ('dispatcherServlets', 'servletFilters' and 'servlets'.
			// Each with their own kind of data inside. Looks like 'dispatcherServlets' contains stuff similar to what we
			// know from Boot 1.x but in slighly different form. We only parse that stuff for now.
			// Contexts without request mappings (e.g. the 'bootstrap' context of Spring Cloud) have
			// no 'mappings' key when read via JMX, so they are skipped
			JSONObject context = obj.optJSONObject(contextId);
			JSONObject mappings = context != null ? context.optJSONObject("mappings") : null;
			if (mappings == null) {
				continue;
			}
			mappingsFound = true;
			JSONArray rmArray = null;
			if (mappings.has("dispatcherServlets") && mappings.getJSONObject("dispatcherServlets").has("dispatcherServlet")) {
				// Regular Web starter endpoints RMs JMX beans format
				rmArray = mappings.getJSONObject("dispatcherServlets").getJSONArray("dispatcherServlet");
			} else if (mappings.has("dispatcherHandlers") && mappings.getJSONObject("dispatcherHandlers").has("webHandler")) {
				// WebFlux endpoints RMs JMX bean format
				rmArray = mappings.getJSONObject("dispatcherHandlers").getJSONArray("webHandler");
			}
			if (rmArray != null) {
				for (Object e : rmArray) {
					JSONObject rm = (JSONObject)e;
					result.add(new LiveRequestMappingBoot2xDispatcherServletMapping(rm));
				}
			}
		}
		// If none of the contexts provides any mappings at all, the application is most likely not fully started yet
		// (e.g. the web context is not initialized). Fail, so that callers know the data is incomplete and can retry.
		if (!obj.isEmpty() && !mappingsFound) {
			throw new IllegalStateException("none of the contexts contains request mappings (yet)");
		}
		return (LiveRequestMapping[]) result.toArray(new LiveRequestMapping[result.size()]);
	}

}
