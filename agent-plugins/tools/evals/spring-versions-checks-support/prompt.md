---
max_turns: 12
allowed_tools: [Read, Glob, Grep, Skill]
tags: [smoke, versions]
expected_outcome: The agent compares the project's Spring Boot 4.0.0 with the latest release 4.2.0, reports 4.0.10 as the latest patch in the installed generation, and distinguishes the two generations' OSS support dates.
---

Is this project on a current Spring Boot version? Compare the project's installed version and latest patch with the latest stable Spring Boot release. Give the OSS support end date for each of those two release generations on its own line, next to the generation it belongs to.
