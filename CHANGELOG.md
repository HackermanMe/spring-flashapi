# Changelog

## [6.0.2](https://github.com/HackermanMe/spring-flashapi/compare/v6.0.1...v6.0.2) (2026-12-26)


### Bug Fixes

* do not retry a webhook that cannot be built ([#60](https://github.com/HackermanMe/spring-flashapi/issues/60)) ([b82f220](https://github.com/HackermanMe/spring-flashapi/commit/b82f220203ea3da3db512d005e5af8ba4d96f296))

## [6.0.1](https://github.com/HackermanMe/spring-flashapi/compare/v6.0.0...v6.0.1) (2026-12-26)


### Bug Fixes

* check a lazy owner when open-in-view is off ([1e99b2a](https://github.com/HackermanMe/spring-flashapi/commit/1e99b2ac826e2f66bd079bb2e4fa940b87671c79))
* expand lazy relations when open-in-view is off ([b320239](https://github.com/HackermanMe/spring-flashapi/commit/b3202394905a027827045e4dcdef48dcb2090cf6))
* expand lazy relations when open-in-view is off ([f75ce36](https://github.com/HackermanMe/spring-flashapi/commit/f75ce36126c99056f42a069d0dca2a329704dc45))
* load the lists of a record before its session closes ([8a5f19f](https://github.com/HackermanMe/spring-flashapi/commit/8a5f19f6ef5c6231dc649c477112ca5e54f914f6))
* load the lists of a record before its session closes ([ee02399](https://github.com/HackermanMe/spring-flashapi/commit/ee0239972c82585b6fc343a9d9c5aeba643cb578))


### Documentation

* put the last guides in English and mend the links between them ([85b330c](https://github.com/HackermanMe/spring-flashapi/commit/85b330ca77b47414a0f495a1781ded3734592be8))
* put the last guides in English and mend the links between them ([fb959af](https://github.com/HackermanMe/spring-flashapi/commit/fb959af64b3defd51d58b397f8050491ab5756b4))

## [6.0.0](https://github.com/HackermanMe/spring-flashapi/compare/v5.0.0...v6.0.0) (2026-12-24)


### ⚠ BREAKING CHANGES

* refuse unknown filters, serve AI agents over MCP and let owners keep their records private
* **openapi:** an unknown filter or operator answers 400 UNKNOWN_FILTER, a filter on a relation that the caller may not list 400 UNSUPPORTED_FILTER. The schemas of openapi.json changed, generated clients must be generated again.

### Features

* describe the entities to interfaces and send events to the path of the entity ([48a5c70](https://github.com/HackermanMe/spring-flashapi/commit/48a5c70dc5171ffe70afe88657d387eed5b7b2ec))
* give the figures of a list, per group ([de9dce0](https://github.com/HackermanMe/spring-flashapi/commit/de9dce095ba022234f49265eed3ca69042e9fda5))
* **mcp:** entities as tools for AI agents, with dry runs, approvals and the agent named in the audit trail ([a1d654c](https://github.com/HackermanMe/spring-flashapi/commit/a1d654cda7b328d287337513784d051bdc363847))
* **mcp:** let the application show the approvals on its own page ([06ed4a9](https://github.com/HackermanMe/spring-flashapi/commit/06ed4a90e08c161340bf037e37bed1d79262f274))
* **openapi:** a schema per entity, nullable fields, ids of relations and x-flashapi for the generators ([a1d654c](https://github.com/HackermanMe/spring-flashapi/commit/a1d654cda7b328d287337513784d051bdc363847))
* refuse unknown filters, serve AI agents over MCP and let owners keep their records private ([a1d654c](https://github.com/HackermanMe/spring-flashapi/commit/a1d654cda7b328d287337513784d051bdc363847))
* **security:** ownerReads shows each user only their own records, in lists, exports, history and events ([a1d654c](https://github.com/HackermanMe/spring-flashapi/commit/a1d654cda7b328d287337513784d051bdc363847))


### Bug Fixes

* name the fields the database refuses, whatever its language ([3c90cee](https://github.com/HackermanMe/spring-flashapi/commit/3c90cee17d0fb5930afa94fc3d4a66e8fc3e07f8))
* **openapi:** mark a mandatory relation as required ([3c90cee](https://github.com/HackermanMe/spring-flashapi/commit/3c90cee17d0fb5930afa94fc3d4a66e8fc3e07f8))
* refuse the deletion date in a write, only a delete sets it ([d3365a4](https://github.com/HackermanMe/spring-flashapi/commit/d3365a4ff267e91db2f3f594fc0ae72c9bc0c55a))
* search wildcards literally, return an empty page past the last one and correct the owner example ([4b7cafe](https://github.com/HackermanMe/spring-flashapi/commit/4b7cafe60a984d1f744dd3cf70a5e0af2d2c9ca7))
* write real dates in XLSX exports, honour fields, and search long texts ([583617b](https://github.com/HackermanMe/spring-flashapi/commit/583617b670df40e2a198729ce98d28fb102907a2))

## [5.0.0](https://github.com/HackermanMe/spring-flashapi/compare/v4.0.0...v5.0.0) (2026-12-15)


### ⚠ BREAKING CHANGES

* the four annotations are removed. Use the matching attributes of @FlashEntity, see docs/migration.md.

### Features

* remove @FlashAudit, @FlashMultiTenant, @FlashWebhook and @FeatureGuard ([42be375](https://github.com/HackermanMe/spring-flashapi/commit/42be37503650983eb4afb4e963cf57714b34765a))


### Bug Fixes

* keep hidden attributes out of what a custom route returns and document it ([112f4e8](https://github.com/HackermanMe/spring-flashapi/commit/112f4e8220312392c63138fc19679bef65cc724f))


### Documentation

* point the installation example to version 4.0.0 ([a1b6899](https://github.com/HackermanMe/spring-flashapi/commit/a1b6899b64ba923ed83cb98719073491b3178100))

## [4.0.0](https://github.com/HackermanMe/spring-flashapi/compare/v3.2.0...v4.0.0) (2026-12-14)


### ⚠ BREAKING CHANGES

* the writes of custom services now produce the audit entries, webhooks and events that the entity enables, in one transaction with the write.
* PDF exports need jasperreports, jasperreports-pdf and jasperreports-jdt 7. Custom .jrxml templates must be converted to the format of version 7.
* an application with multi-tenant entities and no TenantResolver bean no longer starts unless flashapi.tenant.trust-header=true, because the default header can be set by any client.

### Features

* answer errors as problem details with stable codes and localized texts ([36d143c](https://github.com/HackermanMe/spring-flashapi/commit/36d143cf057d4f47e9063256c2c353ecf17af86c)), closes [#48](https://github.com/HackermanMe/spring-flashapi/issues/48)
* deliver audit entries to a central service and detect tampering ([07784e8](https://github.com/HackermanMe/spring-flashapi/commit/07784e8c3b35c249b1314307e3f7e0c2170329d1)), closes [#39](https://github.com/HackermanMe/spring-flashapi/issues/39)
* document the datasets, the background exports and the audit verification in OpenAPI ([776136c](https://github.com/HackermanMe/spring-flashapi/commit/776136c1d6c162c800f2fcce245ab6fe8bb4c0b1))
* give application code the features of the generated API ([19f499d](https://github.com/HackermanMe/spring-flashapi/commit/19f499d1407077c701943ae6a6d5528c5faf9309))
* give export its own permission and report every export ([5a8e702](https://github.com/HackermanMe/spring-flashapi/commit/5a8e70281a3575286b20b6cf340cc7f772330852)), closes [#44](https://github.com/HackermanMe/spring-flashapi/issues/44)
* import CSV and XLSX files with template, dry run and error report ([8a3c059](https://github.com/HackermanMe/spring-flashapi/commit/8a3c059dc4c9447f5420d85ea9ffd7dc393d7101)), closes [#43](https://github.com/HackermanMe/spring-flashapi/issues/43)
* measure every operation and follow requests with a correlation id ([cf41493](https://github.com/HackermanMe/spring-flashapi/commit/cf41493639e4e43430b483991af09ad35e051b6b)), closes [#47](https://github.com/HackermanMe/spring-flashapi/issues/47)
* read permissions from a PermissionResolver bean ([b4d75e4](https://github.com/HackermanMe/spring-flashapi/commit/b4d75e4415f4358cc81c6f00cac4259b89105697)), closes [#35](https://github.com/HackermanMe/spring-flashapi/issues/35)
* require an explicit choice for how tenants are identified ([516e062](https://github.com/HackermanMe/spring-flashapi/commit/516e0629851f162724422cdbb9555937a032c55b))
* resolve the tenant from the token claim or issuer ([3cb87c7](https://github.com/HackermanMe/spring-flashapi/commit/3cb87c77409910a8a1378fceff2f717f7a7fe15d)), closes [#34](https://github.com/HackermanMe/spring-flashapi/issues/34)
* restrict users to data scopes inside a tenant ([208f41c](https://github.com/HackermanMe/spring-flashapi/commit/208f41c81cb78e78e27b74caf33f86134fc58385)), closes [#36](https://github.com/HackermanMe/spring-flashapi/issues/36)
* run large exports in the background ([db47918](https://github.com/HackermanMe/spring-flashapi/commit/db47918addbc62f728240116134fc3ab4c313252)), closes [#41](https://github.com/HackermanMe/spring-flashapi/issues/41)
* run the same artifact on Spring Boot 3 and 4 ([776136c](https://github.com/HackermanMe/spring-flashapi/commit/776136c1d6c162c800f2fcce245ab6fe8bb4c0b1)), closes [#33](https://github.com/HackermanMe/spring-flashapi/issues/33)
* share limits, idempotency keys and events between instances ([b7cf836](https://github.com/HackermanMe/spring-flashapi/commit/b7cf836f0762e973608a5d7a4dc8c244428dd620)), closes [#37](https://github.com/HackermanMe/spring-flashapi/issues/37) [#38](https://github.com/HackermanMe/spring-flashapi/issues/38)
* stream exports and add report datasets with company identity ([5585be4](https://github.com/HackermanMe/spring-flashapi/commit/5585be42fe1b1deb6ea8ff5313b0b07dc8ce0dff)), closes [#40](https://github.com/HackermanMe/spring-flashapi/issues/40) [#42](https://github.com/HackermanMe/spring-flashapi/issues/42)
* support GraalVM native images ([51228c6](https://github.com/HackermanMe/spring-flashapi/commit/51228c68fee674fb0948c59a70e109d5c9feb48f)), closes [#6](https://github.com/HackermanMe/spring-flashapi/issues/6)
* switch any feature off and replace only the writes ([6aa488b](https://github.com/HackermanMe/spring-flashapi/commit/6aa488bdf0d69826649cbaf06f129c1697e94542)), closes [#45](https://github.com/HackermanMe/spring-flashapi/issues/45) [#46](https://github.com/HackermanMe/spring-flashapi/issues/46)


### Bug Fixes

* accept a relation named twice in expand ([768f80d](https://github.com/HackermanMe/spring-flashapi/commit/768f80db6a0ee49723f2b4bcd81c6231cdf8f1e9))
* answer 400 to text filters on fields that are not text ([768f80d](https://github.com/HackermanMe/spring-flashapi/commit/768f80db6a0ee49723f2b4bcd81c6231cdf8f1e9))
* close remaining ownership, soft delete and dashboard gaps ([107d978](https://github.com/HackermanMe/spring-flashapi/commit/107d9783be63c487e3b7889898af063a1769f2c9))
* decode identifiers in URLs, such as john%40x.com ([768f80d](https://github.com/HackermanMe/spring-flashapi/commit/768f80db6a0ee49723f2b4bcd81c6231cdf8f1e9))
* enforce access, tenant and ownership rules on every endpoint ([9d50b07](https://github.com/HackermanMe/spring-flashapi/commit/9d50b07fdffe61766883f6611d200bd573568ed3))
* keep the mappings of the application that accept any HTTP method ([768f80d](https://github.com/HackermanMe/spring-flashapi/commit/768f80db6a0ee49723f2b4bcd81c6231cdf8f1e9))
* let application beans replace the library defaults ([a93e2c1](https://github.com/HackermanMe/spring-flashapi/commit/a93e2c11e76799db25cb557f2ff1801342bffebb))
* move PDF exports to JasperReports 7 ([3273a08](https://github.com/HackermanMe/spring-flashapi/commit/3273a08223fe6315587d1e036dc285c8158e92c2))
* read ids through getters for proxies and support OffsetDateTime soft delete ([6f237ac](https://github.com/HackermanMe/spring-flashapi/commit/6f237acffaa41bd7e07fc84d7fcf1dfe3440f5cd))
* read the name of the user when the Authentication class is not public ([51228c6](https://github.com/HackermanMe/spring-flashapi/commit/51228c68fee674fb0948c59a70e109d5c9feb48f))
* refuse workbooks with impossible row numbers ([768f80d](https://github.com/HackermanMe/spring-flashapi/commit/768f80db6a0ee49723f2b4bcd81c6231cdf8f1e9))
* run the hooks of beans that depend on FlashAPI services ([abe8f83](https://github.com/HackermanMe/spring-flashapi/commit/abe8f8312dd6a12cac7f5b98818bb930c7e903da))
* save the changes of entities enhanced by Hibernate ([51228c6](https://github.com/HackermanMe/spring-flashapi/commit/51228c68fee674fb0948c59a70e109d5c9feb48f))
* send events after commit and run hooks on proxied beans ([9ebb851](https://github.com/HackermanMe/spring-flashapi/commit/9ebb85177ba50f0a36e89ca933814eb0e0c98918))
* the API documentation page no longer trusts the URL of the request, and checks the hash of the Swagger UI files ([776136c](https://github.com/HackermanMe/spring-flashapi/commit/776136c1d6c162c800f2fcce245ab6fe8bb4c0b1))
* the OpenAPI document follows the CORS rules of the application ([776136c](https://github.com/HackermanMe/spring-flashapi/commit/776136c1d6c162c800f2fcce245ab6fe8bb4c0b1))
* write validation messages in the language of the request ([e409c2c](https://github.com/HackermanMe/spring-flashapi/commit/e409c2c17f5a7e6b411ee9f355b14b753a7f8d02))


### Documentation

* describe event timing, hook errors, counters and wide PDF exports ([8fd19d5](https://github.com/HackermanMe/spring-flashapi/commit/8fd19d579ca94af50ac8a19978df8b3eb5044242))
* list every change of behaviour of version 4 in the migration guide ([9fddbc4](https://github.com/HackermanMe/spring-flashapi/commit/9fddbc43605958c3fdd131701f890216bdd0be9d))

## [3.2.0](https://github.com/HackermanMe/spring-flashapi/compare/v3.1.2...v3.2.0) (2026-09-18)


### Features

* implement idempotency keys for duplicate request prevention ([d1b848f](https://github.com/HackermanMe/spring-flashapi/commit/d1b848fd8918ebc8c97be4bba4ea8c611fc7eee2))
* reposition as production SaaS framework with comprehensive guides ([f8a633c](https://github.com/HackermanMe/spring-flashapi/commit/f8a633c53712955f638180a216cfcd09aff730d2))


### Bug Fixes

* auto-register AuditEntry entity for Hibernate scanning ([779aa15](https://github.com/HackermanMe/spring-flashapi/commit/779aa151d99005ed00aaa0f62b6e77c54c794bb1))
* ownership, currentUserField, softDelete and cache resilience ([ebe6373](https://github.com/HackermanMe/spring-flashapi/commit/ebe6373b8ac0ee096495178139631fd924efdf7d))
* register IdempotencyProperties as Spring configuration bean ([b2d48cc](https://github.com/HackermanMe/spring-flashapi/commit/b2d48cc7daa09b5e5e2a926a057ab7f469852aa8))
* resolve multiple SpringBootConfiguration ambiguity in IdempotencyTest ([e2968f4](https://github.com/HackermanMe/spring-flashapi/commit/e2968f4205bd77457cfde78a52fbbacca87da44e))

## [3.1.2](https://github.com/HackermanMe/spring-flashapi/compare/v3.1.1...v3.1.2) (2026-09-05)


### Bug Fixes

* resolve ClassLoader mismatch with Spring Boot DevTools ([39d74e7](https://github.com/HackermanMe/spring-flashapi/commit/39d74e787de16b9af6e409efc51c8644843ad754))

## [3.1.1](https://github.com/HackermanMe/spring-flashapi/compare/v3.1.0...v3.1.1) (2026-09-04)


### Bug Fixes

* auto-configure HookRegistry bean instead of relying on component scan ([3eb5d46](https://github.com/HackermanMe/spring-flashapi/commit/3eb5d4647d8bfe97b904279db37c106bca48afb4))
* improve error handling for currentUserField injection and add write-protection tests ([ce52717](https://github.com/HackermanMe/spring-flashapi/commit/ce52717edf2f93c1016e24d340e8a68501f25ee7))

## [3.1.0](https://github.com/HackermanMe/spring-flashapi/compare/v3.0.1...v3.1.0) (2026-09-02)


### Features

* add FlashPrincipalResolver for type-safe ownership and user injection (Closes [#23](https://github.com/HackermanMe/spring-flashapi/issues/23)) ([934b1f6](https://github.com/HackermanMe/spring-flashapi/commit/934b1f60d01ceb908cbce3ee7b4715667b209f75))

## [3.0.1](https://github.com/HackermanMe/spring-flashapi/compare/v3.0.0...v3.0.1) (2026-09-01)


### Bug Fixes

* update README version to 3.0.0 and fix release-please marker placement ([7fe3cc3](https://github.com/HackermanMe/spring-flashapi/commit/7fe3cc39164e4c9442148d53b01b3b0be8f692c0))

## [3.0.0](https://github.com/HackermanMe/spring-flashapi/compare/v2.0.0...v3.0.0) (2026-09-01)


### ⚠ BREAKING CHANGES

* @FlashAudit, @FlashMultiTenant, @FlashWebhook, and @FeatureGuard are deprecated. Use @FlashEntity attributes instead: audit/trackFields, tenantField, webhook/webhookEvents, maxRecords. Old annotations still work but will be removed in the next major version.

### Features

* add declarative counters via @FlashCounter (Closes [#18](https://github.com/HackermanMe/spring-flashapi/issues/18)) ([8d6aa90](https://github.com/HackermanMe/spring-flashapi/commit/8d6aa90e8f6ce857ab9290ecac2feb397378b6b4))
* add owner-based access control via @FlashSecured ownerField (Closes [#16](https://github.com/HackermanMe/spring-flashapi/issues/16)) ([f5ca20e](https://github.com/HackermanMe/spring-flashapi/commit/f5ca20e26b6c48c7b1b67fd16e16cf433300ecae))
* auto-inject authenticated user via @FlashEntity(currentUserField) (Closes [#17](https://github.com/HackermanMe/spring-flashapi/issues/17)) ([154e4d5](https://github.com/HackermanMe/spring-flashapi/commit/154e4d503d0387398d36d6816777354a4a301608))


### Bug Fixes

* sync README version to 2.0.0 and fix release-please config ([c39efd4](https://github.com/HackermanMe/spring-flashapi/commit/c39efd4c2360b9169404a73e165466b0476d6cfd))


### Documentation

* add migration guide and update release notes for v2.0.0 ([2bac4e2](https://github.com/HackermanMe/spring-flashapi/commit/2bac4e241fde4658940cd20d09082807e18b4793))


### Code Refactoring

* consolidate @FlashAudit, @FlashMultiTenant, @FlashWebhook, @FeatureGuard into @FlashEntity (Closes [#19](https://github.com/HackermanMe/spring-flashapi/issues/19)) ([6d3f237](https://github.com/HackermanMe/spring-flashapi/commit/6d3f23721c8f41067db2493614d358cf2a73efa2))

## [2.0.0](https://github.com/HackermanMe/spring-flashapi/compare/v1.1.0...v2.0.0) (2026-08-31)


### ⚠ BREAKING CHANGES

* flashapi.soft-delete.column-name is renamed to flashapi.soft-delete.attribute-name to accurately reflect that it expects a Java attribute name (e.g., deletedAt), not a SQL column name (e.g., deleted_at)

### Features

* add @FeatureGuard annotation for plan/record-limit enforcement ([#7](https://github.com/HackermanMe/spring-flashapi/issues/7)) ([6876a60](https://github.com/HackermanMe/spring-flashapi/commit/6876a607790e7031d620f6323b00a659bebeb4a0))
* add interactive CRUD dashboard with HTMX and real-time WebSocket ([4754cdf](https://github.com/HackermanMe/spring-flashapi/commit/4754cdfc4a66aae05b3ffb05f9cddb0be5d5f118))
* add lifecycle hooks and relation filters support (Closes [#12](https://github.com/HackermanMe/spring-flashapi/issues/12), [#13](https://github.com/HackermanMe/spring-flashapi/issues/13)) ([f76dc12](https://github.com/HackermanMe/spring-flashapi/commit/f76dc12881a0df7c7cb56672f79aa84878cd2e15))
* add sparse fieldset support with ?fields= query parameter (Closes [#11](https://github.com/HackermanMe/spring-flashapi/issues/11)) ([f12bf40](https://github.com/HackermanMe/spring-flashapi/commit/f12bf4000f79d44b0f875c53f91b90e60bba5482))
* resolve @ManyToOne relations via FK ID in create/update requests (Closes [#8](https://github.com/HackermanMe/spring-flashapi/issues/8)) ([22e6709](https://github.com/HackermanMe/spring-flashapi/commit/22e67095a41d90f604e3c0dbd613e00e5ebaa432))


### Bug Fixes

* add typed error responses for constraint violations and invalid input (Closes [#9](https://github.com/HackermanMe/spring-flashapi/issues/9)) ([9c92903](https://github.com/HackermanMe/spring-flashapi/commit/9c92903cea37baa7468cef26465a5ff8c73925ff))
* correct test assertions and docs for hooks and relation filters ([8b195f4](https://github.com/HackermanMe/spring-flashapi/commit/8b195f41ae99da9127a8a943ae1a518752437381))
* rename soft-delete config from column-name to attribute-name (Closes [#10](https://github.com/HackermanMe/spring-flashapi/issues/10)) ([3a845aa](https://github.com/HackermanMe/spring-flashapi/commit/3a845aafa7ad9ec3c768446f73a7ab61743e1188))
* resolve duplicate operationId in OpenAPI spec for custom controllers ([#4](https://github.com/HackermanMe/spring-flashapi/issues/4)) ([3d4faed](https://github.com/HackermanMe/spring-flashapi/commit/3d4faed3ac906b452fd1f6312b92053d975949cb))
* sync release-please manifest and README version to 1.1.0 ([a135a3a](https://github.com/HackermanMe/spring-flashapi/commit/a135a3a7f2866ddfdd1f36c4628ff303acea85bc)), closes [#4](https://github.com/HackermanMe/spring-flashapi/issues/4)

## [1.1.0](https://github.com/HackermanMe/spring-flashapi/compare/v1.0.0...v1.1.0) (2026-08-11)


### Features

* add production health check endpoints (/health and /ready) ([5a886e9](https://github.com/HackermanMe/spring-flashapi/commit/5a886e94b6de581168bb6681c279135e6918096f))


### Documentation

* add release-please version marker in README ([a6c29e0](https://github.com/HackermanMe/spring-flashapi/commit/a6c29e0158f2880b6bde412311ef6a04cf795acb))
