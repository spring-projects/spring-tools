---
max_turns: 8
allowed_tools: [Read, Glob, Grep, Skill]
tags: [smoke, versions]
expected_outcome: Claude uses spring-versions with the spring-framework portfolio slug and reports Framework 7.1.0 as the current GA with OSS support ending 2027-12-31.
---

Using the Spring Tools release information rather than your memory, what is the current Spring Framework GA release and when does its OSS support end? Query the `spring-framework` portfolio project explicitly.
