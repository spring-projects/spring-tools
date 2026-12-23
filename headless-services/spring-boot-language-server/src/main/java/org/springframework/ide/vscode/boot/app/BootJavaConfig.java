/*******************************************************************************
 * Copyright (c) 2017, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.app;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.ide.vscode.boot.common.SpringProblemCategories;
import org.springframework.ide.vscode.boot.java.lombok.LombokSettings;
import org.springframework.ide.vscode.boot.java.utils.ExcludedSourcePaths;
import org.springframework.ide.vscode.boot.properties.completions.PropertyCompletionSettings;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ProblemCategory.Toggle;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ProblemType;
import org.springframework.ide.vscode.commons.languageserver.util.ListenerList;
import org.springframework.ide.vscode.commons.languageserver.util.Settings;
import org.springframework.ide.vscode.commons.languageserver.util.SettingsStore;
import org.springframework.stereotype.Component;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Boot-Java LS settings
 *
 * @author Alex Boyko
 */
@Component
public class BootJavaConfig implements InitializingBean {

	public static final String STRUCTURE_GIT_BASELINE_ENABLED = "boot-java.structure.git-baseline-enabled";
	public static final String STRUCTURE_GIT_BASELINE_PROMPT = "boot-java.structure.git-baseline-prompt";
	
	private static final String SPRING_IO_API_URL = "https://api.spring.io/projects";

	private static final String SPRING_CALENDAR_API_URL = "https://calendar.spring.io";

	private static final Logger log = LoggerFactory.getLogger(BootJavaConfig.class);
	
	public static final int LIVE_INFORMATION_FETCH_DATA_RETRY_MAX_NO_DEFAULT = 10;
	public static final int LIVE_INFORMATION_FETCH_DATA_RETRY_DELAY_IN_SECONDS_DEFAULT = 3;
	
	public static final boolean VALIDAITON_SPEL_EXPRESSIONS_ENABLED_DEFAULT = true;

	private final SettingsStore settingsStore;
	private volatile Settings settings = new Settings(null);
	private volatile ExcludedSourcePaths excludedSourcePaths = ExcludedSourcePaths.DEFAULT;
	private volatile Set<FeatureFlag> disabledFeatures = Collections.unmodifiableSet(EnumSet.noneOf(FeatureFlag.class));
	private ListenerList<Void> listeners = new ListenerList<Void>();

	public BootJavaConfig(SettingsStore settingsStore) {
		this.settingsStore = settingsStore;
	}

	public int getLiveInformationFetchDataMaxRetryCount() {
		Integer delay = settings.getInt("boot-java", "live-information", "fetch-data", "max-retries");
		return delay != null ? delay.intValue() : LIVE_INFORMATION_FETCH_DATA_RETRY_MAX_NO_DEFAULT;
	}

	public int getLiveInformationFetchDataRetryDelayInSeconds() {
		Integer delay = settings.getInt("boot-java", "live-information", "fetch-data", "retry-delay-in-seconds");
		return delay != null ? delay.intValue() : LIVE_INFORMATION_FETCH_DATA_RETRY_DELAY_IN_SECONDS_DEFAULT;
	}

	public boolean isSpringXMLSupportEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "support-spring-xml-config", "on");
		return enabled != null && enabled.booleanValue();
	}
	
	/**
	 * Whether Kotlin source files are indexed, too. This is an early version of the Kotlin support
	 * and therefore off unless switched on with {@code boot-java.kotlin-support.on}.
	 */
	public boolean isKotlinSupportEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "kotlin-support", "on");
		return enabled != null && enabled.booleanValue();
	}

	public boolean isScanJavaTestSourcesEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "scan-java-test-sources", "on");
		return enabled != null && enabled.booleanValue();
	}
	
	/** Whether types marked as generated (see {@link org.springframework.ide.vscode.boot.java.Annotations#GENERATED_MARKERS}) are excluded */
	public boolean isExcludeGeneratedSourcesEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "exclude-generated-sources", "on");
		return enabled == null || enabled.booleanValue();
	}

	/**
	 * The source files that are left out of indexing and validation, see
	 * {@code boot-java.exclude-generated-sources.patterns}. Build output folders and generated
	 * sources are excluded unless the setting says otherwise.
	 */
	public ExcludedSourcePaths getExcludedSourcePaths() {
		return excludedSourcePaths;
	}

	private static ExcludedSourcePaths parseExcludedSourcePaths(Settings settings) {
		JsonElement patterns = settings.getRawProperty("boot-java", "exclude-generated-sources", "patterns");
		return patterns != null && patterns.isJsonArray()
				? new ExcludedSourcePaths(List.copyOf(settings.getStringSet("boot-java", "exclude-generated-sources", "patterns")))
				: ExcludedSourcePaths.DEFAULT;
	}

	public LombokSettings getLombokSettings() {
		return new LombokSettings(
				Boolean.TRUE.equals(settings.getBoolean("boot-java", "lombok", "on")),
				Boolean.TRUE.equals(settings.getBoolean("boot-java", "lombok", "field-defaults-final")),
				Boolean.TRUE.equals(settings.getBoolean("boot-java", "lombok", "copy-spring-annotations")));
	}

	public boolean isModulithAutoProjectTrackingEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "modulith-project-tracking");
		return enabled == null || enabled.booleanValue();
	}
	
	public boolean isCronInlayHintsEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "cron", "inlay-hints");
		return enabled == null || enabled.booleanValue();
	}
	
	public boolean isShowingAllJvmProcesses() {
		Boolean isAll = settings.getBoolean("boot-java", "live-information", "all-local-java-processes");
		return isAll != null && isAll.booleanValue();
	}
	
	public boolean isJpqlEnabled() {
		Boolean isEnabled = settings.getBoolean("boot-java", "jpql");
		return isEnabled != null && isEnabled.booleanValue();
	}
	
	public boolean isJavaEmbeddedLanguagesSyntaxHighlighting() {
		Boolean isEnabled = settings.getBoolean("boot-java", "embedded-syntax-highlighting");
		return isEnabled != null && isEnabled.booleanValue();
	}
	
	public String[] xmlBeansFoldersToScan() {
		String foldersStr = settings.getString("boot-java", "support-spring-xml-config", "scan-folders");
		if (foldersStr != null) {
			foldersStr = foldersStr.trim().replace("/", File.separator);
		}
		String[] folders = foldersStr == null || foldersStr.isEmpty() ? new String[0] : foldersStr.split("\\s*,\\s*");
		List<String> cleanedFolders = new ArrayList<>(folders.length);
		for (String folder : folders) {
			int startIndex = 0;
			int endIndex = folder.length();
			if (folder.startsWith(File.separator)) {
				startIndex += File.separator.length();
			}
			if (folder.endsWith(File.separator)) {
				endIndex -= File.separator.length();
			}
			if (startIndex > 0 || endIndex < folder.length()) {
				if (startIndex < endIndex) {
					cleanedFolders.add(folder.substring(startIndex, endIndex));
				}
			} else {
				cleanedFolders.add(folder);
			}
		}
		return cleanedFolders.toArray(new String[cleanedFolders.size()]);
	}

	public boolean isSpelExpressionValidationEnabled() {
		Toggle categorySwitch = SpringProblemCategories.SPEL.getToggle();
		return isProblemCategoryEnabled(categorySwitch);
	}
	
	public boolean isUseProjectBuildFileForVersionValidation() {
		Boolean enabled = settings.getBoolean("spring-boot", "ls", "problem-parameters", "version-validation", "use-project-build-file");
		return enabled == null || enabled.booleanValue();
	}

	public boolean isBootVersionValidationEnabled() {
		Toggle categorySwitch = SpringProblemCategories.VERSION_VALIDATION.getToggle();
		return isProblemCategoryEnabled(categorySwitch);
	}
	
	private boolean isProblemCategoryEnabled(Toggle categorySwitch) {
		String enabled = settings.getString(categorySwitch.getPreferenceKey().split("\\."));
		if (enabled == null) {
			return categorySwitch.getDefaultValue() == Toggle.Option.ON;
		} else {
			// Legacy case
			if ("true".equalsIgnoreCase(enabled)) {
				return true;
			} else if ("false".equalsIgnoreCase(enabled)) {
				return false;
			} else {
				return Toggle.Option.valueOf(enabled) == Toggle.Option.ON;
			}
		}
	}
	
	public boolean areXmlHyperlinksEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "support-spring-xml-config", "hyperlinks");
		return enabled != null && enabled.booleanValue();
	}
	
	public boolean isJavaSourceReconcileEnabled() {
		Boolean enabled = getRawSettings().getBoolean("boot-java", "java", "reconcilers");
		return enabled == null || enabled.booleanValue();
	}
	
	public String getSpringIOApiUrl() {
		String url = getRawSettings().getString("boot-java", "io", "api");
		return url == null ? SPRING_IO_API_URL : url;
	}

	/**
	 * Base URL for the Spring release calendar JSON API (used by embedded MCP tools).
	 * Workspace setting path: {@code boot-java} / {@code io} / {@code calendar-api}
	 * (same nesting as {@code boot-java.io.api} for the projects index).
	 */
	public String getSpringCalendarApiUrl() {
		String url = getRawSettings().getString("boot-java", "io", "calendar-api");
		return url == null ? SPRING_CALENDAR_API_URL : url;
	}

	
	public boolean isXmlContentAssistEnabled() {
		Boolean enabled = settings.getBoolean("boot-java", "support-spring-xml-config", "content-assist");
		return enabled != null && enabled.booleanValue();
	}
	
	public void handleConfigurationChange(Settings newConfig) {
		this.settings = newConfig;
		this.disabledFeatures = parseDisabledFeatures(newConfig);
		this.excludedSourcePaths = parseExcludedSourcePaths(newConfig);
		listeners.fire(null);
	}

	public void addListener(Consumer<Void> l) {
		listeners.add(l);
	}

	/** Raw {@code sql-dialect-overrides} value - see {@code SqlDialectResolver}. */
	public JsonElement getSqlDialectOverrides() {
		return settings.getRawProperty("spring-boot", "ls", "problem-parameters", "data-query", "sql-dialect-overrides");
	}

	@Override
	public void afterPropertiesSet() throws Exception {
		settingsStore.onDidChange(this::handleConfigurationChange);
	}
	
	public Set<String> getRecipeDirectories() {
		return settings.getStringSet("boot-java", "rewrite", "scan-directories");
	}
	
	public Set<String> getRecipesFilters() {
		return settings.getStringSet("boot-java", "rewrite", "recipe-filters");
	}

	public Set<String> getRecipeFiles() {
		return settings.getStringSet("boot-java", "rewrite", "scan-files");
	}
	
	public Path getCommonPropertiesFile() {
		String str = settings.getString("boot-java", "common", "properties-metadata");
		return str == null || str.isBlank() ? null : Paths.get(str);
	}
	
	public boolean isBeanInjectionCompletionEnabled() {
		Boolean b = settings.getBoolean("boot-java", "java", "completions", "inject-bean");
		return Boolean.TRUE.equals(b);
	}
	
	public boolean isBeanStructureTreeEnabled() {
		Boolean b = settings.getBoolean("boot-java", "java", "beans-structure-tree");
		return Boolean.TRUE.equals(b);
	}
	
	public boolean isEnabledCodeLensOverDataQueryMethods() {
		Boolean b = settings.getBoolean("boot-java", "java", "codelens-over-query-methods");
		return Boolean.TRUE.equals(b);
	}
	
	public boolean isDataQueryMultiline() {
		Boolean b = settings.getBoolean("boot-java", "code-action", "data-query-multiline");
		return Boolean.TRUE.equals(b);
	}

	public boolean isEnabledCodeLensForWebConfigs() {
		Boolean b = settings.getBoolean("boot-java", "java", "codelens-web-configs-on-controller-classes");
		return Boolean.TRUE.equals(b);
	}

	public boolean isEnabledCodeLensForEventListeners() {
		Boolean b = settings.getBoolean("boot-java", "java", "codelens-event-listeners-on-events");
		return Boolean.TRUE.equals(b);
	}

	/**
	 * Which of the code lenses that have a setting of their own are turned on. Clients don't ask for
	 * the code lenses again when one of these settings changes, so the language server has to tell
	 * them to - see {@code BootLanguageServerInitializer}.
	 */
	public CodeLensSettings getCodeLensSettings() {
		return new CodeLensSettings(isEnabledCodeLensOverDataQueryMethods(), isEnabledCodeLensForWebConfigs(), isEnabledCodeLensForEventListeners());
	}

	public record CodeLensSettings(boolean dataQueryMethods, boolean webConfigs, boolean eventListeners) {
	}

	/**
	 * Whether the logical structure view automatically captures and refreshes a diff baseline from
	 * git activity (see {@code GitBaselineTracker}). Defaults to off: the user is asked whether to
	 * turn it on when they turn on highlighting changes (see {@code GitBaselinePrompt}).
	 */
	public boolean isStructureGitBaselineEnabled() {
		Boolean b = settings.getBoolean("boot-java", "structure", "git-baseline-enabled");
		return Boolean.TRUE.equals(b);
	}

	/**
	 * Whether the user is asked to turn on {@link #isStructureGitBaselineEnabled()} when they turn on
	 * highlighting changes in the logical structure view and it is off. Defaults to on; turned off by
	 * answering "Don't Ask Again".
	 */
	public boolean isStructureGitBaselinePromptEnabled() {
		Boolean b = settings.getBoolean("boot-java", "structure", "git-baseline-prompt");
		return b == null || b.booleanValue();
	}

	/**
	 * Whether the logical structure view shows package nodes for a project that is not a Spring
	 * Modulith one - one per root package, when its types are in more than one. Defaults to on;
	 * turned off, the stereotype groups and types sit right below the project node, whatever the
	 * packages.
	 */
	public boolean isStructurePackageNodesEnabled() {
		Boolean b = settings.getBoolean("boot-java", "structure", "package-nodes");
		return b == null || b.booleanValue();
	}

	/**
	 * Whether the logical structure view also shows projects that are not Spring projects (no
	 * spring-core on the classpath). Defaults to off: only Spring projects are shown.
	 */
	public boolean isStructureShowNonSpringProjectsEnabled() {
		Boolean b = settings.getBoolean("boot-java", "structure", "show-non-spring-projects");
		return b != null && b.booleanValue();
	}

	/**
	 * How many past commit snapshots to retain per project for the logical structure baseline
	 * history. Defaults to 10 and falls back to it for any non-positive value, since at least the
	 * current baseline itself must always be kept.
	 */
	public int getStructureBaselineHistorySize() {
		Integer size = settings.getInt("boot-java", "structure", "baseline-history-size");
		return size == null || size < 1 ? 10 : size;
	}

	/**
	 * Whether the given feature is turned on via the {@code boot-java.feature-flags} setting, an object
	 * mapping feature ids to {@code true} or {@code false}. A feature is only turned off by an explicit
	 * {@code false}; a missing setting, a missing id or a non-boolean value leaves it on.
	 */
	public boolean isFeatureEnabled(FeatureFlag feature) {
		return !disabledFeatures.contains(feature);
	}

	/**
	 * The features that are turned off by the current {@code boot-java.feature-flags} setting.
	 */
	public Set<FeatureFlag> getDisabledFeatures() {
		return disabledFeatures;
	}

	private static Set<FeatureFlag> parseDisabledFeatures(Settings settings) {
		EnumSet<FeatureFlag> disabled = EnumSet.noneOf(FeatureFlag.class);
		JsonElement flags = settings.getRawProperty("boot-java", "feature-flags");
		if (flags != null && flags.isJsonObject()) {
			for (Map.Entry<String, JsonElement> entry : flags.getAsJsonObject().entrySet()) {
				Optional<FeatureFlag> feature = FeatureFlag.fromId(entry.getKey());
				JsonElement value = entry.getValue();
				if (feature.isEmpty()) {
					log.warn("Unknown feature id in boot-java.feature-flags: '{}'", entry.getKey());
				}
				else if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
					log.warn("Value for feature id '{}' in boot-java.feature-flags is not a boolean: {}", entry.getKey(), value);
				}
				else if (!value.getAsBoolean()) {
					disabled.add(feature.get());
				}
			}
		}
		else if (flags != null && !flags.isJsonNull()) {
			log.warn("boot-java.feature-flags must be an object mapping feature ids to true or false: {}", flags);
		}
		return Collections.unmodifiableSet(disabled);
	}

	public Settings getRawSettings() {
		return settings;
	}
	
	public Toggle.Option getProblemApplicability(ProblemType problem) {
		try {
			if (problem != null && problem.getCategory() != null && problem.getCategory().getToggle() != null) {
				Toggle toggle = problem.getCategory().getToggle();
				String s = settings.getString((toggle.getPreferenceKey()).split("\\."));
				try {
					return s == null || s.isEmpty() ? toggle.getDefaultValue() : Toggle.Option.valueOf(s);
				} catch (IllegalArgumentException e) {
					// handle backward compatibility case of 'true'/'false'
					Boolean b = Boolean.valueOf(s);
					if (b == null) {
						throw e;
					} else {
						return b.booleanValue() ? Toggle.Option.ON : Toggle.Option.OFF;
					}
				}
			}
		} catch (Exception e) {
			log.error("", e);
		}
		return Toggle.Option.AUTO;
	}
	
	public PropertyCompletionSettings getPropertyCompletionSettings() {
		Boolean elidePrefix = settings.getBoolean("boot-java", "properties", "completions", "elide-prefix");
		return new PropertyCompletionSettings(
				elidePrefix != null && elidePrefix.booleanValue()
		);
	}
	
	public JsonObject getJavaValidationSettingsJson() {
		JsonObject javaValidationsJson = new JsonObject();

		// Capture all per-problem-code severity overrides (spring-boot.ls.problem.*)
		JsonElement severitySettings = getRawSettings().getRawProperty("spring-boot", "ls", "problem");
		javaValidationsJson.add("severity", severitySettings != null ? severitySettings : new JsonObject());

		// Capture all validation toggle settings (boot-java.validation.*) so that
		// ON/OFF/AUTO changes are also reflected in the cache key
		JsonElement toggleSettings = getRawSettings().getRawProperty("boot-java", "validation");
		javaValidationsJson.add("toggles", toggleSettings != null ? toggleSettings : new JsonObject());

		return javaValidationsJson;
	}

}
