# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Spring Boot 2.6.13 service (Java 8) — part of the `fx-project` ecosystem. Package root: `com.fx.freecode`.

## Build & Test Commands

- **Build:** `mvn clean package`
- **Run:** `mvn spring-boot:run`
- **Run all tests:** `mvn test`
- **Run a single test class:** `mvn test -Dtest=ClassName`
- **Run a single test method:** `mvn test -Dtest=ClassName#methodName`

## Architecture

Standard Maven project layout (`src/main/java`, `src/test/java`). Entry point is `FreeCodeApplication` with `@SpringBootApplication`.

Spring Boot plugin repackage is configured but skipped by default (`<skip>true</skip>`); set it to `false` when building a deployable fat JAR.
