# November 2026 Spring releases

Verified against Spring’s release announcements, dependency management, and project generation metadata on December 1, 2026.

| Generation | November GA | OSS support ends |
| --- | --- | --- |
| Spring Boot 4.2 | 4.2.0 | 2027-12-31 |
| Spring Boot 4.1 | 4.1.3 | 2027-07-31 |
| Spring Boot 4.0 | 4.0.10 | 2026-12-31 |
| Spring Framework 7.1 | 7.1.0 | 2027-12-31 |
| Spring Security 7.2 | 7.2.0 | 2027-12-31 |
| Spring Cloud 2026.0 (Boot 4.2) | 2026.0.0 | 2027-12-31 |
| Spring Cloud 2025.1 (Boot 4.0 and 4.1) | 2025.1.5 | 2027-07-31 |

[Spring release calendar](https://spring.io/projects/#release-calendar) · [Boot generations](https://api.spring.io/projects/spring-boot/generations) · [Framework generations](https://api.spring.io/projects/spring-framework/generations) · [Security generations](https://api.spring.io/projects/spring-security/generations) · [Cloud generations](https://api.spring.io/projects/spring-cloud/generations)

The language server already inherits Boot 4.2.0 and uses Spring AI 2.1.0. In addition to Framework and Security, the Boot BOM covers Spring Data 2026.1.0, AMQP, Kafka, LDAP and Session 4.2.0, Batch 6.1.0, GraphQL 2.1.0, HATEOAS 3.2.0, Integration 7.2.0, REST Docs 4.1.0, Web Services 5.1.0, Reactor 2026.0.0, Micrometer 1.18.0 and Micrometer Tracing 1.8.0. Cloud and Modulith use separate release trains. [Boot dependency upgrades](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.2-Release-Notes#dependency-upgrades) · [Spring AI 2.1](https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/) · [Spring Modulith 2.2](https://spring.io/blog/2026/11/19/spring-modulith-2-2-ga-2-1-3-and-2-0-10-released/)

`@DefaultValue` began resolving property placeholders in Boot 4.2.0-M2. Framework 7.1 adds HTTP `QUERY` through `@RequestMapping` and functional method predicates, which the existing indexer already understands. Cloud Commons 5.1.x links to Cloud 2026.0.x and Boot 4.2.x in the live generation metadata used by version validation. [Boot milestone notes](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.2.0-M2-Release-Notes#property-placeholders-and-defaultvalue) · [Framework 7.1 notes](https://github.com/spring-projects/spring-framework/wiki/Spring-Framework-7.1-Release-Notes#http-query-support) · [Cloud Commons generations](https://api.spring.io/projects/spring-cloud-commons/generations)

The Spring Cloud generation list still includes named trains such as Finchley and Hoxton before the calendar-versioned trains. The latest-release tool skips those names while looking up the support window for a numeric release. [Cloud generations](https://api.spring.io/projects/spring-cloud/generations)
