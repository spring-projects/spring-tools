---
max_turns: 12
allowed_tools: [Read, Glob, Grep, Skill]
tags: [smoke, architecture]
expected_outcome: Claude describes the project's components from the language server's logical structure - the Sf7ValidationApplication entry point, the Config and WebConfig configuration classes and the TestController REST controller - with their stereotypes.
---

Give me an architecture overview of this project using the language server's `getLogicalStructure` tool: which Spring components exist and what role (stereotype) does each one play?
