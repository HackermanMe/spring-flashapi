# Working on this repository

Spring FlashAPI turns JPA entities into a REST API and an MCP server. One Maven module, package `io.github.hackermanme.flashapi`. The Python version (`flashapi`) and the TypeScript client (`flashapi-client`) share its HTTP contract.

## Commands

```bash
./mvnw -B test                                    # a few minutes; add -DforkCount=4 -DreuseForks=true to go faster
./mvnw -B test -Dtest=McpTest                     # one class
./mvnw -B test -Pboot4 -Dspring-boot.version=4.2.0  # Spring Boot 4
```

Java 21, Spring Boot 3.2 and later: code that only compiles on one of the two versions breaks the other. CI runs both, and `src/test/minimal-app`, an application without any optional dependency.

## Where things are

| Path | What |
|------|------|
| `annotation/`, `registry/` | The annotations, and `EntityMetadata`: what is known of an entity at startup |
| `controller/FlashRouteRegistrar` | Declares the routes. `RequestGate` applies access, tenant, owner, limits and metrics to all of them |
| `controller/FlashController` | One per entity: HTTP in, HTTP out |
| `service/GenericCrudService` | Queries, writes, filters |
| `service/FlashOperations` | The same operations for the code of applications |
| `security/`, `tenant/` | Who may do what, on which records |
| `controller/Mcp*` | The MCP server |
| `openapi/OpenApiGenerator`, `controller/DescribeEndpoint` | `openapi.json`, and `/describe` for the interfaces of the client |
| `src/test/resources/contract/cases.json` | The cases shared with the other repositories |

## Rules

- A new way to reach records goes through `RequestGate`, never around it.
- Spring Security, WebSocket, Redis, POI, Jasper and Micrometer are optional. A class that names one of their types must not be loaded without it: keep it in a class apart, and in `src/test/minimal-app` check that it starts.
- Errors are problem documents with a stable `ErrorCode`, and a text in `errors.properties` and `errors_fr.properties`. Never send an SQL error, a class name or a stack trace.
- Hidden and write-only attributes never leave the server: not in answers, errors, OpenAPI, MCP tools, webhooks, events or exports.
- Reflection on a new class of the library needs an entry in `aot/FlashRuntimeHints`.
- `cases.json` is the same file in the three repositories: change it everywhere or nowhere.
- Commits follow Conventional Commits, the changelog and the versions are written by release-please. Do not edit them.
- Documentation is plain English, without em dashes.
