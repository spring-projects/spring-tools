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
package org.springframework.ide.vscode.boot.java;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Constants containing various fully-qualified annotation names.
 *
 * @author Kris De Volder
 */
public class Annotations {
	
	// Context
	
	public static final String BEAN = "org.springframework.context.annotation.Bean";
	public static final String PROFILE = "org.springframework.context.annotation.Profile";
	public static final String CONDITIONAL = "org.springframework.context.annotation.Conditional";
	public static final String IMPORT = "org.springframework.context.annotation.Import";
	public static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";

	public static final String COMPONENT = "org.springframework.stereotype.Component";
	public static final String CONTROLLER = "org.springframework.stereotype.Controller";
	public static final String SERVICE = "org.springframework.stereotype.Service";
	public static final String REPOSITORY = "org.springframework.stereotype.Repository";
	
	public static final String SCOPE = "org.springframework.context.annotation.Scope";
	public static final String SCOPED_PROXY_MODE = "org.springframework.context.annotation.ScopedProxyMode";
	public static final String DEPENDS_ON = "org.springframework.context.annotation.DependsOn";

	public static final String SPRING_REQUEST_SCOPE = "org.springframework.web.context.annotation.RequestScope";
	public static final String SPRING_SESSION_SCOPE = "org.springframework.web.context.annotation.SessionScope";
	public static final String SPRING_APPLICATION_SCOPE = "org.springframework.web.context.annotation.ApplicationScope";

	public static final String EVENT_LISTENER = "org.springframework.context.event.EventListener";

	public static final String APPLICATION_LISTENER = "org.springframework.context.ApplicationListener";
	public static final String EVENT_PUBLISHER = "org.springframework.context.ApplicationEventPublisher";

	public static final String CONTEXT_CONFIGURATION = "org.springframework.test.context.ContextConfiguration";
	public static final String SPRING_JUNIT_CONFIG = "org.springframework.test.context.junit.jupiter.SpringJUnitConfig";
	public static final String SPRING_EXTENSION = "org.springframework.test.context.junit.jupiter.SpringExtension";
	public static final String JUNIT_EXTEND_WITH = "org.junit.jupiter.api.extension.ExtendWith";

	public static final String SCHEDULED = "org.springframework.scheduling.annotation.Scheduled";

	// AOT

	/** annotations that code generators put on the types they generate, among them Spring AOT's */
	public static final List<String> GENERATED_MARKERS = List.of(
			"org.springframework.aot.generate.Generated",
			"javax.annotation.processing.Generated",
			"javax.annotation.Generated",
			"jakarta.annotation.Generated",
			"lombok.Generated");

	// Beans
	
	public static final String AUTOWIRED = "org.springframework.beans.factory.annotation.Autowired";
	public static final String QUALIFIER = "org.springframework.beans.factory.annotation.Qualifier";
	public static final String VALUE = "org.springframework.beans.factory.annotation.Value";
	
	public static final String BEAN_REGISTRAR_INTERFACE = "org.springframework.beans.factory.BeanRegistrar";
	public static final String BEAN_REGISTRY_INTERFACE = "org.springframework.beans.factory.BeanRegistry";

	// Validation
	
	public static final String VALIDATED = "org.springframework.validation.annotation.Validated";
	public static final String VALID_JAKARTA = "jakarta.validation.Valid";
	public static final String VALID_JAVAX = "javax.validation.Valid";
	
	public static final Set<String> BEAN_VALIDATION_ANNOTATIONS = Set.of(
			VALID_JAKARTA,
			VALID_JAVAX,
			"jakarta.validation.constraints.NotNull",
			"jakarta.validation.constraints.NotEmpty",
			"jakarta.validation.constraints.NotBlank",
			"jakarta.validation.constraints.Size",
			"jakarta.validation.constraints.Min",
			"jakarta.validation.constraints.Max",
			"jakarta.validation.constraints.Email",
			"jakarta.validation.constraints.Pattern",
			"jakarta.validation.constraints.Positive",
			"jakarta.validation.constraints.PositiveOrZero",
			"jakarta.validation.constraints.Negative",
			"jakarta.validation.constraints.NegativeOrZero",
			"jakarta.validation.constraints.Past",
			"jakarta.validation.constraints.PastOrPresent",
			"jakarta.validation.constraints.Future",
			"jakarta.validation.constraints.FutureOrPresent",
			"jakarta.validation.constraints.Digits",
			"jakarta.validation.constraints.DecimalMin",
			"jakarta.validation.constraints.DecimalMax",
			"jakarta.validation.constraints.AssertTrue",
			"jakarta.validation.constraints.AssertFalse",
			"jakarta.validation.constraints.Null",
			"javax.validation.constraints.NotNull",
			"javax.validation.constraints.NotEmpty",
			"javax.validation.constraints.NotBlank",
			"javax.validation.constraints.Size",
			"javax.validation.constraints.Min",
			"javax.validation.constraints.Max",
			"javax.validation.constraints.Email",
			"javax.validation.constraints.Pattern",
			"javax.validation.constraints.Positive",
			"javax.validation.constraints.PositiveOrZero",
			"javax.validation.constraints.Negative",
			"javax.validation.constraints.NegativeOrZero",
			"javax.validation.constraints.Past",
			"javax.validation.constraints.PastOrPresent",
			"javax.validation.constraints.Future",
			"javax.validation.constraints.FutureOrPresent",
			"javax.validation.constraints.Digits",
			"javax.validation.constraints.DecimalMin",
			"javax.validation.constraints.DecimalMax",
			"javax.validation.constraints.AssertTrue",
			"javax.validation.constraints.AssertFalse",
			"javax.validation.constraints.Null"
	);

	// Javax - Jakarta
	
	public static final String RESOURCE_JAVAX = "javax.annotation.Resource";
	public static final String RESOURCE_JAKARTA = "jakarta.annotation.Resource";
	
	public static final String INJECT_JAVAX = "javax.inject.Inject";
	public static final String INJECT_JAKARTA = "jakarta.inject.Inject";

	public static final String NAMED_JAVAX = "javax.inject.Named";
	public static final String NAMED_JAKARTA = "jakarta.inject.Named";
	
	public static final Set<String> NAMED_ANNOTATIONS = Set.of(Annotations.NAMED_JAKARTA, Annotations.NAMED_JAVAX);

	public static final Set<String> JAKARTA_ANNOTATIONS = Set.of(
			Annotations.RESOURCE_JAKARTA, Annotations.INJECT_JAKARTA, Annotations.NAMED_JAKARTA,
			Annotations.RESOURCE_JAVAX, Annotations.INJECT_JAVAX, Annotations.NAMED_JAVAX
	);

	// Web
	
	public static final String REST_CONTROLLER = "org.springframework.web.bind.annotation.RestController";
	public static final String RESPONSE_BODY = "org.springframework.web.bind.annotation.ResponseBody";
	public static final String MODEL_ATTRIBUTE = "org.springframework.web.bind.annotation.ModelAttribute";

	public static final String SPRING_REQUEST_MAPPING = "org.springframework.web.bind.annotation.RequestMapping";
	public static final String SPRING_GET_MAPPING = "org.springframework.web.bind.annotation.GetMapping";
	public static final String SPRING_POST_MAPPING = "org.springframework.web.bind.annotation.PostMapping";
	public static final String SPRING_PUT_MAPPING = "org.springframework.web.bind.annotation.PutMapping";
	public static final String SPRING_DELETE_MAPPING = "org.springframework.web.bind.annotation.DeleteMapping";
	public static final String SPRING_PATCH_MAPPING = "org.springframework.web.bind.annotation.PatchMapping";
	
	public static final String HTTP_EXCHANGE = "org.springframework.web.service.annotation.HttpExchange";
	public static final String GET_EXCHANGE = "org.springframework.web.service.annotation.GetExchange";
	public static final String POST_EXCHANGE = "org.springframework.web.service.annotation.PostExchange";
	public static final String PUT_EXCHANGE = "org.springframework.web.service.annotation.PutExchange";
	public static final String DELETE_EXCHANGE = "org.springframework.web.service.annotation.DeleteExchange";
	public static final String PATCH_EXCHANGE = "org.springframework.web.service.annotation.PatchExchange";
	
	public static final Set<String> EXCHANGE_ANNOTATIONS = Set.of(
			Annotations.HTTP_EXCHANGE,
			Annotations.GET_EXCHANGE,
			Annotations.POST_EXCHANGE,
			Annotations.PUT_EXCHANGE,
			Annotations.DELETE_EXCHANGE,
			Annotations.PATCH_EXCHANGE
			);
	
	public static final String WEB_MVC_CONFIGURER_INTERFACE = "org.springframework.web.servlet.config.annotation.WebMvcConfigurer";
	public static final String WEB_MVC_API_VERSION_CONFIGURER_INTERFACE = "org.springframework.web.servlet.config.annotation.ApiVersionConfigurer";
	public static final String WEB_MVC_PATH_MATCH_CONFIGURER_INTERFACE = "org.springframework.web.servlet.config.annotation.PathMatchConfigurer";
	
	public static final String WEB_FLUX_CONFIGURER_INTERFACE = "org.springframework.web.reactive.config.WebFluxConfigurer";
	public static final String WEB_FLUX_API_VERSION_CONFIGURER_INTERFACE = "org.springframework.web.reactive.config.ApiVersionConfigurer";
	public static final String WEB_FLUX_PATH_MATCH_CONFIGURER_INTERFACE = "org.springframework.web.reactive.config.PathMatchConfigurer";

	/** Spring Framework 7+ location (spring-web module). */
	public static final String HANDLER_TYPE_PREDICATE = "org.springframework.web.method.HandlerTypePredicate";
	/** Spring Framework 5/6 location (spring-webmvc module). */
	public static final String HANDLER_TYPE_PREDICATE_LEGACY = "org.springframework.web.servlet.handler.HandlerTypePredicate";
	public static final Set<String> HANDLER_TYPE_PREDICATE_TYPES = Set.of(HANDLER_TYPE_PREDICATE, HANDLER_TYPE_PREDICATE_LEGACY);

	// Boot

	public static final String BOOT_APP = "org.springframework.boot.autoconfigure.SpringBootApplication";
	public static final String BOOT_APP_CONFIGURATION = "org.springframework.boot.SpringBootConfiguration";
	
	public static final String CONDITIONAL_ON_BEAN = "org.springframework.boot.autoconfigure.condition.ConditionalOnBean";
	public static final String CONDITIONAL_ON_MISSING_BEAN = "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean";
	public static final String CONDITIONAL_ON_PROPERTY = "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty";
	public static final String CONDITIONAL_ON_RESOURCE = "org.springframework.boot.autoconfigure.condition.ConditionalOnResource";
	public static final String CONDITIONAL_ON_CLASS = "org.springframework.boot.autoconfigure.condition.ConditionalOnClass";
	public static final String CONDITIONAL_ON_MISSING_CLASS = "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass";
	public static final String CONDITIONAL_ON_CLOUD_PLATFORM = "org.springframework.boot.autoconfigure.condition.ConditionalOnCloudPlatform";
	public static final String CONDITIONAL_ON_WEB_APPLICATION = "org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication";
	public static final String CONDITIONAL_ON_NOT_WEB_APPLICATION = "org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication";
	public static final String CONDITIONAL_ON_ENABLED_INFO_CONTRIBUTOR = "org.springframework.boot.actuate.autoconfigure.ConditionalOnEnabledInfoContributor";
	public static final String CONDITIONAL_ON_ENABLED_RESOURCE_CHAIN = "org.springframework.boot.autoconfigure.web.ConditionalOnEnabledResourceChain";
	public static final String CONDITIONAL_ON_ENABLED_ENDPOINT = "org.springframework.boot.actuate.condition.ConditionalOnEnabledEndpoint";             // <= == == == == double checking necessary
	public static final String CONDITIONAL_ON_ENABLED_HEALTH_INDICATOR = "org.springframework.boot.actuate.autoconfigure.ConditionalOnEnabledHealthIndicator";
	public static final String CONDITIONAL_ON_EXPRESSION = "org.springframework.boot.autoconfigure.condition.ConditionalOnExpression";
	public static final String CONDITIONAL_ON_JAVA = "org.springframework.boot.autoconfigure.condition.ConditionalOnJava";
	public static final String CONDITIONAL_ON_JNDI = "org.springframework.boot.autoconfigure.condition.ConditionalOnJndi";
	public static final String CONDITIONAL_ON_SINGLE_CANDIDATE = "org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate";

	public static final String CONFIGURATION_PROPERTIES = "org.springframework.boot.context.properties.ConfigurationProperties";
	
	public static final String SPRING_BOOT_TEST = "org.springframework.boot.test.context.SpringBootTest";

	/**
	 * '@SpringBootTest' and the Spring Boot test slice annotations. Each of these is
	 * meta-annotated with '@ExtendWith(SpringExtension.class)' as of Spring Boot 2.1.0.
	 * Spring Boot 4.0 moved the slices out of 'spring-boot-test-autoconfigure' into
	 * per-technology '*-test' modules, so both the 2.x/3.x and the 4.x locations are listed.
	 */
	public static final List<String> SPRING_BOOT_TEST_ANNOTATIONS = List.of(
			SPRING_BOOT_TEST,
			// Spring Boot 2.x / 3.x (spring-boot-test-autoconfigure)
			"org.springframework.boot.test.autoconfigure.jdbc.JdbcTest",
			"org.springframework.boot.test.autoconfigure.web.client.RestClientTest",
			"org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest",
			"org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest",
			"org.springframework.boot.test.autoconfigure.graphql.GraphQlTest",
			"org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest",
			"org.springframework.boot.test.autoconfigure.webservices.client.WebServiceClientTest",
			"org.springframework.boot.test.autoconfigure.webservices.server.WebServiceServerTest",
			"org.springframework.boot.test.autoconfigure.jooq.JooqTest",
			"org.springframework.boot.test.autoconfigure.json.JsonTest",
			"org.springframework.boot.test.autoconfigure.data.cassandra.DataCassandraTest",
			"org.springframework.boot.test.autoconfigure.data.couchbase.DataCouchbaseTest",
			"org.springframework.boot.test.autoconfigure.data.elasticsearch.DataElasticsearchTest",
			"org.springframework.boot.test.autoconfigure.data.jdbc.DataJdbcTest",
			"org.springframework.boot.test.autoconfigure.data.ldap.DataLdapTest",
			"org.springframework.boot.test.autoconfigure.data.mongo.DataMongoTest",
			"org.springframework.boot.test.autoconfigure.data.neo4j.DataNeo4jTest",
			"org.springframework.boot.test.autoconfigure.data.r2dbc.DataR2dbcTest",
			"org.springframework.boot.test.autoconfigure.data.redis.DataRedisTest",
			// Spring Boot 4.x (per-technology test modules; '@JsonTest' keeps its 3.x location)
			"org.springframework.boot.jdbc.test.autoconfigure.JdbcTest",
			"org.springframework.boot.restclient.test.autoconfigure.RestClientTest",
			"org.springframework.boot.webclient.test.autoconfigure.WebClientTest",
			"org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest",
			"org.springframework.boot.webflux.test.autoconfigure.WebFluxTest",
			"org.springframework.boot.graphql.test.autoconfigure.GraphQlTest",
			"org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest",
			"org.springframework.boot.webservices.test.autoconfigure.client.WebServiceClientTest",
			"org.springframework.boot.webservices.test.autoconfigure.server.WebServiceServerTest",
			"org.springframework.boot.jooq.test.autoconfigure.JooqTest",
			"org.springframework.boot.data.cassandra.test.autoconfigure.DataCassandraTest",
			"org.springframework.boot.data.couchbase.test.autoconfigure.DataCouchbaseTest",
			"org.springframework.boot.data.elasticsearch.test.autoconfigure.DataElasticsearchTest",
			"org.springframework.boot.data.jdbc.test.autoconfigure.DataJdbcTest",
			"org.springframework.boot.data.ldap.test.autoconfigure.DataLdapTest",
			"org.springframework.boot.data.mongodb.test.autoconfigure.DataMongoTest",
			"org.springframework.boot.data.neo4j.test.autoconfigure.DataNeo4jTest",
			"org.springframework.boot.data.r2dbc.test.autoconfigure.DataR2dbcTest",
			"org.springframework.boot.data.redis.test.autoconfigure.DataRedisTest"
	);

	// Data

	public static final String REPOSITORY_DEFINITION = "org.springframework.data.repository.RepositoryDefinition";
	public static final String NO_REPO_BEAN = "org.springframework.data.repository.NoRepositoryBean";
	public static final String SPRING_ENTITY_ID = "org.springframework.data.annotation.Id";
	
	public static final String JPA_JAKARTA_ENTITY_ID = "jakarta.persistence.Id"; 
	public static final String JPA_JAVAX_ENTITY_ID = "javax.persistence.Id";
	public static final String JPA_JAKARTA_EMBEDDED_ID = "jakarta.persistence.EmbeddedId"; 
	public static final String JPA_JAVAX_EMBEDDED_ID = "javax.persistence.EmbeddedId";
	public static final String JPA_JAKARTA_ID_CLASS = "jakarta.persistence.IdClass"; 
	public static final String JPA_JAVAX_ID_CLASS = "javax.persistence.IdClass";
	public static final String JPA_JAKARTA_NAMED_QUERY = "jakarta.persistence.NamedQuery"; 
	public static final String JPA_JAVAX_NAMED_QUERY = "javax.persistence.NamedQuery";

	public static final String DATA_QUERY_META_ANNOTATION = "org.springframework.data.annotation.QueryAnnotation";
	public static final String DATA_JPA_QUERY = "org.springframework.data.jpa.repository.Query";
	public static final String DATA_JPA_NATIVE_QUERY = "org.springframework.data.jpa.repository.NativeQuery";
	public static final String DATA_MONGODB_QUERY = "org.springframework.data.mongodb.repository.Query";
	public static final String DATA_REST_BASE_PATH_AWARE_CONTROLLER = "org.springframework.data.rest.webmvc.BasePathAwareController";
	public static final String DATA_JDBC_QUERY = "org.springframework.data.jdbc.repository.query.Query";
	
	public static final String PROPERTY_NAME = "org.springframework.boot.context.properties.bind.Name";

	// Cloud
	
	public static final String FEIGN_CLIENT = "org.springframework.cloud.openfeign.FeignClient";
	public static final String LOAD_BALANCER_CLIENT = "org.springframework.cloud.loadbalancer.annotation.LoadBalancerClient";
	public static final String LOAD_BALANCER_CLIENTS = "org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients";
	
	// AOP
	
	public static final Map<String, String> AOP_ANNOTATIONS = Map.of(
	        "org.aspectj.lang.annotation.Pointcut", "Pointcut",
	        "org.aspectj.lang.annotation.Before", "Before",
	        "org.aspectj.lang.annotation.Around", "Around",
	        "org.aspectj.lang.annotation.After", "After",
	        "org.aspectj.lang.annotation.AfterReturning", "AfterReturning",
	        "org.aspectj.lang.annotation.AfterThrowing", "AfterThrowing",
	        "org.aspectj.lang.annotation.DeclareParents", "DeclareParents"
	);
	
	// JMolecules
	
	public static final String JMOLECULES_STEREOTYPE = "org.jmolecules.stereotype.Stereotype";
	public static final String JMOLECULES_SERVICE = "org.jmolecules.ddd.annotation.Service";
	public static final String JMOLECULES_REPOSITORY = "org.jmolecules.ddd.annotation.Repository";
	public static final String JMOLECULES_FACTORY = "org.jmolecules.ddd.annotation.Factory";
	public static final String JMOLECULES_DOMAIN_EVENT_HANDLER = "org.jmolecules.event.annotation.DomainEventHandler";
	
	// Modulith / Events

	public static final String ASYNC = "org.springframework.scheduling.annotation.Async";
	public static final String TRANSACTIONAL = "org.springframework.transaction.annotation.Transactional";
	public static final String TRANSACTIONAL_EVENT_LISTENER = "org.springframework.transaction.event.TransactionalEventListener";
	public static final String APPLICATION_MODULE_LISTENER = "org.springframework.modulith.events.ApplicationModuleListener";

	// Spring AI

	public static final String SPRING_AI_TOOL = "org.springframework.ai.tool.annotation.Tool";
	public static final String SPRING_AI_MCP_TOOL = "org.springframework.ai.mcp.annotation.McpTool";
	public static final String SPRING_AI_MCP_PROMPT = "org.springframework.ai.mcp.annotation.McpPrompt";
	public static final String SPRING_AI_MCP_RESOURCE = "org.springframework.ai.mcp.annotation.McpResource";
	public static final String SPRING_AI_MCP_COMPLETE = "org.springframework.ai.mcp.annotation.McpComplete";
	public static final String SPRING_AI_MCP_ELICITATION = "org.springframework.ai.mcp.annotation.McpElicitation";
	public static final String SPRING_AI_MCP_SAMPLING = "org.springframework.ai.mcp.annotation.McpSampling";
	public static final String SPRING_AI_MCP_TOOL_PARAM = "org.springframework.ai.mcp.annotation.McpToolParam";
	
}
