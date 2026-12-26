# stores-service — Store bounded context

Part of the OMS. System-wide map, rules and other services: **`oms-workspace`**
(https://github.com/domt97/oms-workspace — `CLAUDE.md`, `architecture/`). Read it before any change
that publishes/consumes events or calls another service.

Cross-repo steps are workspace skills: `change-event`, `change-api`, `add-migration`, `add-aws-resource`. How much review a
change gets: workspace `CLAUDE.md` → *Review policy*. Branches, CI and oms-core releases in full: workspace
`architecture/delivery.md`.

## Owns

Stores (config, address, business hours, availability windows), the store's **own product catalog**
(products, SKUs, images), collections, Excel product import, and **who may act for a merchant** (ADR 0008:
`merchant_members`, `merchant_member_stores`, V12). Publishes `ProductCreated`, `ProductUpdated` and
`MerchantMemberChanged`. Postgres DB `store`, schema `store` (owns `merchants`); files in S3. Port **8048**; actuator on the management port **9048**.

### Members and access (ADR 0008)
- **Spring Security** through oms-core 1.3.x (`infrastructure/security/SecurityConfig`, `oms.security` in
  `application.yaml`): `/v1` **ENFORCE** (401 without a token) except three anonymous storefront reads: `GET` store detail,
  product search and product detail (`anonymous-paths`; the same ones oms-gateway opens, so change both together). Their
  use cases check no membership, and `ownerId` in store answers is always null (a sent one is ignored; V16 cleared `stores.owner_id`, a later release drops the column). `/internal`:
  `internal-mode: ENFORCE`, a service token (audience `oms-internal`) whose `azp` is named **for that path** in
  `app.security.internal-access` (`InternalAccess`: `order-quote` → `order-service`, `ops`; `cart-items` → `cart-service`),
  else 401, or 403 for another client and for a path without an entry; a new endpoint or caller is added there first;
  `/v1/store/admin/**` needs the realm role `platform-admin` from an `oms-admin` token. Every other path is
  denied (Swagger only with `oms.security.public-docs`, localdev; actuator only on the management port). `@CurrentUser
  UserId` in controllers.
- **Seller endpoints** (stores, settings, catalog, collections, import, the merchant's details): every use case calls
  `SellerAccessGuard` **first**, with the merchant and store of the path and the `actor` of its command. Answers: request
  shape 400 → not an ACTIVE member 404 "Merchant not found" → store not held 404 "Store not found" → role 403 → the use
  case's own checks (that the store is the merchant's stays one of them: the guard lets an OWNER pass for any store id).

  | Guard method | Who | Used by |
  |---|---|---|
  | `requireMember` | any member | merchant details |
  | `requireStoreRead` | any member holding the store | collection reads |
  | `lockStoreEditor` | OWNER, or a MANAGER holding the store | every store, catalog and collection write |
  | `lockOwner` | OWNER | create store |
  | `requireStoreEditor` | as `lockStoreEditor`, no lock | import upload; import before its transaction |

  The `lock…` methods take the acting member's row `FOR SHARE` and decide on it as locked, so a removal, edit or transfer
  of that member is entirely before the write (refused) or after it.
- **Registration** requires a signed-in user, who becomes the OWNER (v0); its snapshot is published in the registration's
  transaction. At most one ACTIVE OWNER per merchant is a constraint (`uk_merchant_members_one_owner`, partial unique
  index); a merchant registered before sign-in was required has none until the admin assigns one.
- **At most 5 registered merchants per account** (BR-MER-11, `Merchant.MAX_REGISTERED_PER_USER`), for the life of the
  account: `merchant_registration_counters` (V15), counted in the registration's transaction
  (`MerchantRegistrationCounterRepository.countOne`, one conditional statement and the transaction's first write), so a
  registration that fails uses no place. A transfer or an admin assignment never changes a counter. Order: 401 → 400 →
  code taken 409 `MERCHANT_CODE_TAKEN` → limit 409 `MERCHANT_LIMIT_REACHED`; the code comes first, so a repeat after a
  lost answer never reads as the limit once the first has committed. V15 counted the merchants of before: each for the
  user of its first member row, if that row was created within a minute of the merchant. A registration that waits 10 s
  for another one of the same account is a 500 with nothing written.
- **Admin** (`AdminMemberController`): `POST /v1/store/admin/merchants/{m}/owner {userId}` assigns or transfers the
  OWNER (old OWNER REMOVED **first**, then the target promoted or inserted; the target already OWNER → 200, nothing
  written); `POST /v1/store/admin/merchant-members/republish {merchantId?, after?}` re-sends snapshots (version + 1, at
  most 500 members or 5 s per call, one transaction per member; finished only when `busy` is false and `nextCursor` is
  null; a busy member stops the call so none is passed over).
- **Store code** (BR-STO-01, `Store.initStore`): 1-20 of A-Z, 0-9 and `_`, unique in the merchant, never changes: it
  becomes part of every order number. Trimmed, checked, then put in capitals, **in this order** (`toUpperCase` turns `ı`
  into `I`); V18 put the old ones in capitals and holds the rule (`ck_stores_code`).
- **One currency per store** (BR-STO-09): a 3-letter ISO 4217 code of real money, checked when the store is created
  (`StoreConfig.forNewStore`) and fixed from then on (decided 2026-12-25). Every price is in it: create, update and
  import compare in capitals (`StoreProduct.checkCurrencies`) and name at most 10 SKUs. Never check a currency in the
  `StoreConfig` builder: rows read from the database use it, and a store with an old bad value must still open. A store
  without a usable currency in its settings answers 400 to every write that needs it. V18 put the stored ones in
  capitals: order-service and cart-service compare them with the SKU's exactly (`vnd` would sell nothing).
- **Reads**: `GET /v1/store/me/memberships` (own ACTIVE memberships), `GET /v1/store/merchants/{m}/stores` (the stores
  the member holds, all for the OWNER; a non-member gets the same 404 as an unknown merchant). Keyset pages, `pageSize`
  1..50 (default 20), opaque `after`.
- **Invitations** (`InvitationController`, V13 `merchant_invitations`, `merchant_invitation_stores`): `POST
  /v1/store/merchants/{merchantId}/invitations {role, storeIds}` → 201 `{invitationId, code, expiresAt}` (`no-store`): the
  OWNER invites a MANAGER or STAFF for any of its stores or none (U11); a MANAGER only STAFF, for ≥ 1 store it holds
  (403 otherwise; a store it does not hold → 404 "Store not found"); STAFF 403. `GET …/invitations` (OWNER all; a MANAGER
  only those it could create now, U15; status EXPIRED derived), `POST …/invitations/{invitationId}/revoke` (repeat =
  nothing written; accepted → 409). 7 days, single use, ≤ 100 stores, never OWNER (`MerchantInvitation`). One predicate,
  `MerchantInvitation.couldBeCreatedBy`, decides invite, the MANAGER's list and revoke, and accept's re-check (A2b).
  Revoke checks the actor **before** reading the invitation, so STAFF and strangers never learn whether an id exists.
  **Accept** `POST /v1/store/invitations/accept {code}` (`InvitationAcceptController`; no merchant in the path: the code
  names it, master plan §3): the invitation by its code hash `FOR UPDATE` → status (accepted → 409 `INVITATION_USED`, also
  on a retry; revoked, expired or unknown → 404) → the creator `FOR SHARE` and the accepter `FOR NO KEY UPDATE` in
  `MemberLocks.plan` order (one row in the stronger mode when they are the same) → U12 on the locked creator (409
  `INVITATION_INVALID`) → the accepter: ACTIVE → 409 `ALREADY_MEMBER`; REMOVED → rejoins (same id, v+1, the invitation's
  role, e.g. an ex-OWNER as MANAGER); none → a new member v0 (a concurrent insert's 23505 on
  `uk_merchant_members_merchant_user` → `ALREADY_MEMBER`) → its stores → its snapshot → the invitation ACCEPTED. A refusal
  writes nothing; the invitation stays PENDING.
- **Members** (`MerchantMemberController`, A3): `GET /v1/store/merchants/{merchantId}/members` (ACTIVE members only;
  OWNER all, itself included; a MANAGER itself and the STAFF it may handle; STAFF 403; items `{memberId, userId, role,
  storeIds, status, version}`, each row's stores read in the same statement; index `idx_merchant_members_merchant`, V14),
  `PUT …/members/{memberId} {role, storeIds, version}` and `POST …/members/{memberId}/remove`. One predicate,
  `MerchantMember.canBeHandledBy`, decides edit and remove: the OWNER any ACTIVE MANAGER or STAFF; a MANAGER only STAFF
  with ≥ 1 store, all its own, and grants only its own stores, at least one (`MerchantAccessPolicy.checkGrant`, shared
  with invite); nobody edits itself (403) or the OWNER; a member the actor may not see, REMOVED or absent → 404 "Member
  not found" (a MANAGER never learns which id is the OWNER's). `MerchantMember.isListedFor` is the list's predicate (the
  SQL is tested against it). Order: request shape 400 → actor 404/403, own id 403 (before any lock) → actor `FOR SHARE`
  and target `FOR NO KEY UPDATE` (`MemberTargetLocks`, `MemberLocks` order; never the merchant row or an invitation) →
  target visible 404 → grant 403/404 → **the same role and stores: 200, nothing written** (a retry after a lost answer
  is harmless) → the client's version ≠ the locked one: 409 `MEMBER_CHANGED` → update, stores replaced, one snapshot.
  Remove carries no version: REMOVED with its last role, its store rows **deleted in the same transaction**, one
  snapshot; the OWNER repeating it: 200, nothing written; a MANAGER: 404 (the removed STAFF has no stores left, so it
  cannot see it). An edit never reactivates a REMOVED member (404): only an invitation does. Not decided by a rule:
  edit and remove ignore the merchant's status (Q35) and may grant a closed store.
- **Error codes** (API: renaming one is BREAKING): 409 `OWNER_CONFLICT` (the target's row was written meanwhile), 409
  `INVITATION_USED` (an accepted invitation: revoke, or accept again), 409 `INVITATION_INVALID` (U12 at accept), 409
  `ALREADY_MEMBER` (accept by an active member), 409 `MEMBER_CHANGED` (an edit carried a version the member no longer
  has: reload), 409 `MERCHANT_CODE_TAKEN` and `MERCHANT_LIMIT_REACHED` (registration), 409
  `STORE_CODE_TAKEN` (create store), 409 `STORE_CURRENCY_FIXED` (settings with another currency), 503 `MEMBER_BUSY` + `Retry-After: 1` (a member write's lock wait
  ran out, or a seller write waited 2 s for the acting member's row; nothing written). An invalid user id or request shape is a 400 that never echoes it. The member 404s ("Merchant / Store /
  Invitation / Member not found", `MemberAccessNotFoundException`) and the invitation 409s log at INFO without a stack trace.
- **Event** `MerchantMemberChanged` (`OutboxEventHelper.createMerchantMemberChangedOutboxEvent`, key = memberId): the
  full snapshot after every member write, in the same transaction, `version` = the committed one. Shape (contract
  `allOf`): ACTIVE OWNER `allStores: true`, no stores; ACTIVE MANAGER/STAFF its stores (≤ 100); REMOVED its last role,
  no stores. Never the author (`updated_by_user_id`) and no email or name (BR-USR-07).

### Actuator, metrics and alerts
- **Actuator** only on the management port (`management.server.port`, 9048), health and metrics only, not authenticated:
  keep 9048 off the public network; oms-gateway never routes `/actuator`. `ManagementPortRequestMatcher` compares the
  request's **socket** port with `local.management.port`, read per request; never a header, a literal 9048 or the
  configured port. Exposing another endpoint needs both `application.yaml` and `SecurityConfig`.
- Health includes the database: with it down, the answer (503) can take the pool's `connection-timeout`, 20 s. Give a
  probe a longer timeout, and never restart the service on it.
- **Metrics** (`/actuator/metrics`, besides Spring Boot's own; the only tag of ours is `reason`, never an id):

  | Metric | Counts |
  |---|---|
  | `store.security.denied{reason}` | the security chains: MISSING_TOKEN, INVALID_TOKEN, FORBIDDEN (admin paths, a service not named for the `/internal` path, or a path without an entry), KEYS_UNAVAILABLE |
  | `store.access.denied{reason}` | the access checks (`StoreExceptionHandler`): NOT_FOUND (not a member, store not held, wrong member or invitation id), FORBIDDEN (role or action not allowed) |
  | `store.member.busy` | 503 `MEMBER_BUSY`: a lock wait, deadlock or deadline of a member write, or a seller write's wait for the acting member's row; not the admin republish, which answers a busy member with 200 |
  | `store.cart_items.refused` | 503 `CART_ITEMS_BUSY`: no permit for another cart read |
  | `store.order_quote.refused` | 503 `ORDER_QUOTE_BUSY`: no permit for another order quote |
  | `store.schedule.unreadable` | a store answered to `order-quote` or `cart-items` as closed because its time zone or business day cannot be read |
  | `store.merchant.limit_reached` | 409 `MERCHANT_LIMIT_REACHED`: a registration beyond the account's 5 |
  | `security.jwks.fetch.failures` | gauge: failed fetches of the signing keys in a row |

- **Not counted:** an OWNER naming another merchant's store on a store, catalog, collection or import endpoint. The guard
  lets an OWNER pass for any store id and the use case answers an ordinary 404, so these metrics do not detect that kind
  of probing. Invite and member edit do count it.
- **Alerts** to define with the alert backend (open question 70 in oms-workspace): `security.jwks.fetch.failures` > 0 for
  2 min; any KEYS_UNAVAILABLE; a spike of INVALID_TOKEN; `store.access.denied` rising (a wrong setting, or someone trying
  ids; see *Not counted*); `store.member.busy` rising (a member or invitation row stays locked, or the database is slow);
  `store.cart_items.refused` rising (carts show unknown prices: the database is slow, or 4 cart reads at once are too few);
  `store.order_quote.refused` rising (a placement asks again every second within its 20 s and only then rejects the
  checkout for good with `STORE_UNAVAILABLE`; a delivery quote gives up and the shopper asks again);
  `store.schedule.unreadable` > 0 (a store that never sells: find it by its time zone and business hours).

## Layout (`com.dotran.oms.store`)

| Layer | Package | Contains |
|-------|---------|----------|
| Domain (no Spring) | `domain/model` | Aggregates `Merchant`, `Store`, `StoreProduct` (+ `ProductSku`, `ProductImage`), `StoreCollection`, `StoreAvailability`, `BusinessHour` |
| | `domain/valueobject`, `enums`, `event`, `exception` | `StoreConfig`; statuses; `OutboxEvent`, `ProductCreatedEvent`, `ProductUpdatedEvent`; domain exceptions |
| Application | `application/usecase/<area>` | Inbound port interfaces `XxxUseCase` |
| | `application/service/<area>` | `@UseCase` implementations `XxxService`, `@Transactional` here |
| | `application/command`, `dto`, `mapper` | `XxxCmd` in, `XxxDto` out, MapStruct mappers |
| | `application/repository`, `client` | Outbound ports (persistence, other services) |
| | `application/event/OutboxEventHelper` | Builds outbox events |
| | `application/impex` | Excel import pipeline (built on `oms-core` `AbstractImportTemplate`) |
| Infrastructure | `infrastructure/rest/{api,dto,mapper,exception}` | `@WebAdapter` controllers, `XxxRequest/XxxResponse`, `StoreExceptionHandler` |
| | `infrastructure/rest/internal` | `@Hidden` controllers for other services under `/internal/v1/store/...` (not in the public OpenAPI, not proxied by oms-web) |
| | `infrastructure/persistence/{entity,jpa}` | `@PersistenceAdapter` adapters, JPA entities, `SpringDataXxxRepository` |
| | `infrastructure/mapper`, `cloud`, `excel`, `client`, `swagger` | Entity ↔ domain mappers; S3; Excel import reader (`ProductExcelReader`); stub clients for other services; OpenAPI groups |

Areas used across packages: `merchant`, `member`, `invitation`, `store`, `storeconfig`, `storeproduct`, `collection`, `impex`,
`orderquote`, `cartitems`. `infrastructure/security`: `SecurityConfig`, `InternalAccess`, `InternalClientRule`, `ManagementPortRequestMatcher`,
`MicrometerSecurityDenialListener`; `infrastructure/metrics`: `AccessRefusalMetrics`, `InternalReadMetrics`. Members are persisted with plain JDBC
(`MerchantMemberPersistenceAdapter`), not JPA.

## Logging (MDC)

Every log line carries the MDC (`logging.pattern.correlation: "[%X] "`): `requestId` (from `X-Request-Id` or generated,
echoed in the response) and the request values listed in `app.logging.mdc.fields` (oms-core `MdcProperties`; defaults:
`merchantId`, `storeId`, `productId`, `inventoryId`, `collectionId`, `storeAvailabilityId` as UUID path variables), set by oms-core
(`RequestIdFilter`, `MdcRequestFieldsInterceptor`). To log another path/query value (e.g. `sku`), add it under
`app.logging.mdc.fields` in `application.yaml` with a format (`uuid`, `code` or `pattern`; query values are chosen by
the caller, so never take a tenant id from the query); prefer `<thing>Id` path
variables over `{id}` so the defaults apply. Every outbox row stores the request's propagated MDC keys in `correlation_context` (`OutboxEventPersistenceAdapter` via
oms-core `MdcPropagation.capture()`; V9); Debezium sends it as the Kafka header `correlationContext`, so inventory's
consumer logs under the same `requestId` (ADR 0004). Outbox rows are also logged at DEBUG with their `eventId`
(`OutboxEventPersistenceAdapter`; enable with `logging.level.com.dotran.oms.store.infrastructure.persistence.OutboxEventPersistenceAdapter: DEBUG`),
which inventory's consumer logs too. In application code only `MdcScope` writes the MDC (the oms-core filter and interceptor manage their own keys); a new executor
or `@Async` needs a `TaskDecorator` that copies it (none today).

## Adding a use case — checklist

1. **Domain**: put the rule in the aggregate method (e.g. `Store.close()` throws `StoreAlreadyClosedException`). No Spring, no setters from outside; aggregates reference others by typed ID.
2. **Port**: `application/usecase/<area>/XxxUseCase` + `application/command/<area>/XxxCmd` (carry `MerchantId` and, for a seller endpoint, `UserId actor`).
3. **Service**: `application/service/<area>/XxxService` annotated `@UseCase`, `@Transactional` on the method; **a seller use case calls `SellerAccessGuard` as its first statement** (a write: a `lock…` method and `@Transactional(timeout = 10)`), then load via repository port, call domain, save.
4. **Event?** If other contexts must know: build with `OutboxEventHelper`, save with `OutboxEventRepository` **in the same transaction**. Never use a Kafka client. Topic = `eventType` (PascalCase, unique across OMS). Add the JSON Schema + row to `oms-workspace/architecture/`.
5. **REST**: controller under `/v1/store/merchants/{merchantId}/stores/...`, request DTO with Jakarta validation, `@CurrentUser UserId actor` as the first parameter and set on the command, map Request → Cmd and Dto → Response in `infrastructure/rest/mapper`.
6. **Errors**: domain exception → handler in `StoreExceptionHandler` (extends `oms-core` `GlobalExceptionHandler`); messages in `common/constants/Constants`.
7. **Persistence**: Flyway migration `src/main/resources/db/migration/V<next>__<what>.sql` (latest is `V18`); never edit an applied migration. (Exception, decided 2026-10-29 while only local databases existed: `V3` was edited in place for update-product — `product_skus.store_id`/`removed_at`, `UNIQUE (store_id, sku)`, `store_products.version` — and local DBs were recreated. Don't repeat this once any shared environment exists.) Top-level tables carry `merchant_id`; child tables are scoped through `store_id`. Exception: `merchant_registration_counters` is keyed by `user_id` (it counts per account, not per merchant). Exception: `store.debezium_heartbeat`
   belongs to the connector setup (`development` repo `sql/store-outbox-cdc.sql`), has no `merchant_id` and is not managed by
   Flyway today — do not add a migration for it while that script creates it (open question 55 in oms-workspace).
8. **Tests** (mirror the package): domain model test, service test, controller test, adapter test. A seller endpoint also goes into `SellerUseCaseAccessTest`, `SellerSecuritySliceTest`, the table of `EndpointAccessMatrixIT` and the lists of `SellerApplicationIT` (the last two fail when a handler is missing).

## Tests

- **Unit** (`./gradlew test`): JUnit 5 + Mockito, no DB. Most classes need no Spring context. Exceptions:
  `MemberSecuritySliceTest`, `InvitationSecuritySliceTest`, `MemberManagementSliceTest`, `SellerSecuritySliceTest` (`@WebMvcTest` with
  `SecurityConfig` and `jwt()`: which paths need a token, the admin role
  and client, the error bodies; `jwt()` bypasses the decoder, so issuer, audience and expiry are oms-core's tests),
  `SecurityConfigPropertiesTest` (the committed `oms.security`, since the integration job is not a required check), `SecurityConfigStartupTest` (which `internal-access` lists stop a start; none with OPEN),
  `CoreProfileConfigTest` (also the actuator's port and exposure). `SellerSecuritySliceTest` also proves that actuator is
  closed on the main port. Contract: `MerchantMemberChangedContractTest` validates the helper's payloads (through the
  application `ObjectMapper` and `valueToTree`, as the outbox adapter) against `src/contractTest/resources` (byte-equal
  copies of the workspace schemas: re-copy when one changes) with networknt.
- **Integration** (`./gradlew integrationTest`, Docker; CI job `Integration tests`): Testcontainers `postgres:16-alpine`
  (`wal_level=logical`), Flyway into schema `store`, the JPA slice with the persistence adapters and the member services
  (`support/PostgresIT`); the outbox is always empty, so `support/WalSlot` reads what Debezium would publish. `MemberSqlIT`
  (V12 constraints by name), `MerchantRegistrationIT` (merchant + OWNER + event in one commit), `MerchantLimitIT` (the 5 per account, what gives a
  place back, two registrations at once), `FlywayV15MigrationIT` (V15's count on a scratch schema stopped at V14), `FlywayV16MigrationIT`, `FlywayV18MigrationIT` (what it changes and what stops it), `OwnerTransferIT` (order,
  races, a held row → `MEMBER_BUSY`, a member insert never waits on the transfer's merchant lock, the target inserted
  meanwhile → 409), `RepublishIT`, `InvitationSqlIT` (V13 by name), `InvitationWriteIT`, `InvitationListIT` (U15
  filter, keyset, query plans), `InvitationConcurrencyIT`, `InvitationAcceptIT` (every accept case, the snapshot's
  contents in the WAL), `InvitationAcceptRaceIT` (one code twice, one user twice, accept vs revoke, the creator removed or
  shrunk while the accept waits, swapped accepts in both id orders, republish, busy), `MemberListIT` (the SQL vs
  `isListedFor` row by row, keyset, an actor changed after its read, the main scan's index by name after `ANALYZE`),
  `MemberEditIT` (writes and snapshots, refusals and no-ops write nothing, removal deletes the store rows so the REMOVED
  row still locks and republishes, a failing outbox leaves nothing), `MemberEditRaceIT` (each test holds one side, a raw
  writer or a real service in a held transaction, and sees the other wait: M5 both orders, a transfer, the U12 edit vs
  accept, two edits, republish, a rejoin, busy), `EndpointAccessMatrixIT` (full application: every handler has a
  decided access; the invitation code reaches no log line even with `org.springframework.web` at DEBUG). On
  `SellerApplicationIT` (full application, S3 mocked, every seller endpoint as a request that would succeed):
  `SellerAccessIT` (each endpoint by each role: the answer, no table changed, nothing published), `SellerWriteRaceIT`
  (every write waits for the acting member's row, and each 503 is counted; removal, edit and transfer in both orders; the lock timeout is put
  back), `SellerWriteTimeoutIT` (the transaction deadlines, a registration's included).
  `StoreCodeAndCurrencyIT` (on `SellerApplicationIT`: each answer of the store code and currency rules; a refusal changes
  no table and publishes nothing; two stores created at once with one code).
  `ManagementPortIT` (real servers on two random ports: what each port answers). `CartItemsIT` (exact pairs, unusual codes, the
  picture, the number of statements through `pg_stat_statements`, query plans, the 2 s deadline, the 5th read refused;
  the 3rd order quote refused while a cart read runs).

## Git workflow

Branch **from `develop`** and open PRs **into `develop`** (`feature/...`, `fix/...`, `docs/...`).
`master` only receives `develop` through release PRs — never target `master` directly.

## Build & run

oms-core: locally `../oms-core` next to this repo is used as a composite build (`oms-workspace/scripts/sync-repos.sh`);
CI and releases use the pinned `coreVersion` (`gradle.properties`) from GitHub Packages (ADR 0005). To take an oms-core
change: merge it into oms-core `master` with its `version` bumped (published automatically), then bump `coreVersion` in a PR. Without `../oms-core` a local build needs
`gpr.user`/`gpr.key` (classic token, `read:packages`) in `~/.gradle/gradle.properties`. Never merge an `-rc` pin (`core-pin` check).
Infra from the `development` repo (Postgres with `wal_level=logical`, Kafka, Kafka Connect, LocalStack).
`./gradlew bootRun --args='--spring.profiles.active=localdev'` → Swagger at `http://localhost:8048/swagger-ui.html`
(health at `http://localhost:9048/actuator/health`; Keycloak from `development` on port 8180; localdev sets `OMS_SECURITY_ISSUER_URI` / `OMS_SECURITY_JWK_SET_URI` and
public API docs; elsewhere both are required).
In Docker: `Dockerfile` copies the jar that `./gradlew bootJar` built; `development`'s `docker/apps.sh up` builds and starts it
(its `docs/local-apps.md`). A setting with a `localhost` default needs its container address in that repo's `docker-compose.apps.yml`.
Profile `core` is always included (`spring.profiles.include` in `application.yaml`): the springdoc and AWS client settings
(`aws.region`, `endpoint`, `access-key`, `secret-key`) come from oms-core's `application-core.yaml`, so the OpenAPI JSON is at
`/api-docs`. A profile file wins over `application.yaml`: override those values with an environment variable or in
`application-localdev.yaml`, not in `application.yaml` (`CoreProfileConfigTest`).

## Pitfalls

- **The outbox is always empty**: `OutboxEventPersistenceAdapter` inserts each row with `id = eventId` (native SQL, so the Kafka header `id` equals the payload `eventId`) and deletes it in the same transaction (`@Transactional(MANDATORY)`: every caller must already be in a transaction). Debezium publishes the INSERT from the WAL through an insert-only publication (`development` repo `sql/store-outbox-cdc.sql`). Never read `outbox_events` to find what was published, and never write it with JPA. A lost or recreated replication slot loses the events of the gap for good: `development` `docs/connectors.md`, *Runbook (postgres-cdc)*.
- Payload JSON goes through `objectMapper.valueToTree` before the string (`OutboxEventPersistenceAdapter.payloadJson`): it strips BigDecimal trailing zeros, so `ProductUpdated` prices are published as before (`120000.00` → `120000`). Keep that step, or the published text changes.
- Adding an outbox column that the Debezium connector places (header or envelope) needs the order in the `development` repo's `docs/connectors.md` (*Changing an outbox connector*): migration first, wait until the slot passes it (by WAL position: the table is empty), then the connector config. The other order fails the connector task and stops every event.

- `ProductCreatedEvent` and `ProductUpdatedEvent` are also defined in inventory-service (`infrastructure/message/dto`); the contract is `oms-workspace/architecture/contracts/events/*.schema.json`. Changing fields here breaks the consumer — change the schema and both sides, keep backward compatible.
- `ProductCreated` (version 0) and `ProductUpdated` (version ≥ 1, full catalog snapshot) are published; closing a store does **not** notify anyone yet.
- **Product version** (`store_products.version`): only `StoreProductPersistenceAdapter.bumpVersion` (guarded native UPDATE) writes it; the JPA column is `insertable/updatable = false`. No other path may update existing product, SKU or image rows (create/import insert, collections touch `product_collections` only) — otherwise the version stops protecting updates.
- **Update order** (`UpdateStoreProductService`): `replace()` on the domain object → version check → bump (row lock) → SKU code check (JPQL, before any entity is changed) → `applyChanges` (in place on the managed entity, then flush) → outbox. Never `setSkus`/`setImages` on a managed entity (orphan removal breaks); the event version is `cmd.version + 1`.
- **Removed SKUs** stay in `product_skus` (`removed_at`) and keep their code reserved in the store (`uk_product_skus_store_sku`). `StoreProduct.getSkus()` (and every read built on it) leaves them out; only `StoreProduct.replace()` uses `getAllSkusIncludingRemoved()`. Each PUT loads all rows, removed ones included.
- **Excel import writes in one transaction**: `StoreProductImportHandler.process` saves the products and their `ProductCreated` outbox rows inside `TransactionTemplate.execute`, so they commit or roll back together; validation and transform run before it. The oms-core template calls `process` on `this`, so `@Transactional` on it would be ignored — keep the `TransactionTemplate`, and never move the outbox write back to `postImport`. Its first statement is `accessGuard.lockStoreEditor`; its deadline is `app.import.write-timeout` (30 s), because it holds the importer's member row that long. `ImportProductService` rethrows `ForbiddenException`, `MemberAccessNotFoundException` and `MemberBusyException`: a refused caller gets 403, 404 or 503, never 200 FAILED. Never make `ImportProductService` transactional: its catch-all (→ 200 FAILED) would then commit products without their events. The S3 read stays outside the transaction. **File location (BR-CAT-16)**: the client sends only `fileName`; the bucket comes from `aws.s3.store-product-bucket` (`S3Properties`; no default outside `localdev`, so startup fails if `AWS_S3_STORE_PRODUCT_BUCKET` is unset or blank; localdev `localdev-store-products` = Terraform) and the key is `{merchantId}/{storeId}/imports/{fileName}` (`S3Properties.importKey`, merchant and store from the path). `ImportFileName` is the rule (1–255 UTF-8 bytes, no `/` `\`, no Unicode Cc/Cf/Zl/Zp, no lone surrogate, not `.`/`..` → 400) and runs first in `ImportProductService`; never take a bucket or a folder from the request again. A missing object (`NoSuchKey`) → 404; the role needs `s3:ListBucket` on the prefix, or S3 answers 403 and the import ends in 500. Status table: `ImportProductService` / `ProductExcelReader` Javadoc (400 file name, 401, 403 and 404 access, checked again after the slot wait and in the write transaction, 404 merchant/store/file, 409 store already importing, 503 server busy or `MEMBER_BUSY`, 400 file shape and limits, 422 not Excel, 200 FAILED rule broken with nothing written, generic message for internal errors).
- **Import upload (BR-CAT-17)**: `POST …/products/import-uploads` (`CreateImportUploadService`) checks the size (1..`max-bytes`, 400), the caller (404, 403), merchant and store (404), picks `{uuid}.xlsx` and returns a presigned PUT from `S3ImportUploadSigner` (bucket and key from `S3Properties.importKey`, the same location the reader reads; signed content length, xlsx content type and tag `purpose=import-upload`, which the `development` lifecycle rule deletes after 7 days; valid `app.import.upload-url-ttl`, 15 min, at most 1 h). `sizeBytes` is the exact size (a `BigDecimal` with 18 digits at most, so 1.5 is a 400, not a 1-byte URL). The URL is a bearer link: never log it, never put it in a `toString` or an exception message; the response is `Cache-Control: no-store`. `S3PresignerConfig` copies the branches of oms-core `S3Config` (kept here because only this service presigns, system rule 6): change both together, move it to oms-core when a second context presigns. The signing role needs `s3:PutObject` and `s3:PutObjectTagging` on `*/*/imports/*`.
- **Excel import limits (BR-CAT-13)** live in `ProductImportLimits` (`app.import.*`). `ProductExcelReader` streams the file: S3 object copied to a temp file (≤ 5 MB, download aborted beyond), opened lazily (`OPCPackage.open(File, READ)`), only the three import sheets read with SAX, row caps per sheet and a text/styles budget. Never go back to `XSSFWorkbook`/`WorkbookFactory` (they load every cell into heap). `java.io.tmpdir` must be writable. The zip's central directory is checked first (POI would otherwise read every entry into memory). Concurrency: one import per store (409); server slots = heap / `heap-per-import-bytes` − 1, at most `max-permits` (4, the database pool is 12), waiting up to `slot-wait-seconds` with at most `max-waiting` waiters (503 otherwise); the reader sets POI's `ZipSecureFile` max entry size and min inflate ratio JVM-wide. Measured at -Xmx512m: 3 imports at the budgets ≤ 367 MB heap.
- **Collection membership (add/remove-products) is idempotent (BR-CAT-15)** and written with single native statements in `SpringDataStoreCollectionRepository`: `INSERT … SELECT … ORDER BY p.id ON CONFLICT DO NOTHING` and a `DELETE` that locks rows `ORDER BY product_id FOR UPDATE`. Always send every requested id (never filter against the loaded collection: it may be stale), never an empty list (native `IN ()`), keep the SQL ordering (overlapping requests would deadlock), and re-read after (`clearAutomatically`). A lock failure becomes 409 (`CollectionChangedConcurrentlyException`).
- **Order quote (internal, ADR 0007)**: `POST /internal/v1/store/merchants/{merchantId}/stores/{storeId}/order-quote`
  (`GetOrderQuoteService`) is read by order-service at placement and for a delivery quote. It is **advisory, not a
  reservation**: statuses (store, merchant, SKU, product) and currencies are returned raw and order-service applies the
  placement rules. Open = `Store.openAt` (BR-STO-02, BR-STO-04): ACTIVE, inside today's hours in the store's time zone, no
  availability window covering now; every reason is reported, and an unreadable time zone or business day is
  `INVALID_SCHEDULE` (closed, WARN log, never a 500). The "covering now" test is the JPQL in
  `SpringDataStoreAvailabilityRepository.findActiveCovering` only (an `Instant` bound like the writes; never add a second
  time filter on read-back values). SKUs: 0..100 codes (400 above or for no list), de-duplicated in request order, matched
  exactly; unknown, removed, null, blank, > 100-character or NUL-containing codes → `found = false` (never a 400 for the whole store),
  read with one JPQL projection (`findSkuQuoteRows`, no aggregate loaded). Only
  its clients in `app.security.internal-access` may call it. "Now" comes from the `Clock` bean (`ClockConfig`).
  **Never make this use case `@Transactional`**: as for the cart items below, `LimitedReads` takes one of 2 permits
  (`app.order-quote`, `OrderQuoteLimits`) before the transaction and its connection; none within 400 ms → 503
  `ORDER_QUOTE_BUSY` + `Retry-After: 1`, also for a store that would be a 404. A read over 2 s is a 500; the wait for a
  connection (up to 20 s, with the permit held) comes on top when the pool is used up. order-service gives
  a call 3 s and repeats a 5xx once, at once; a second one rejects the checkout, except this 503: a placement asks again
  every second within its 20 s for all stores.
- **Cart items (internal, ADR 0011)**: `POST /internal/v1/store/cart-items` (`GetCartItemsService`), for cart-service only:
  1..10 stores, each once, each with at least one code, 1..100 codes in all (400 otherwise); **four queries whatever the
  size** (`CartItemsIT` counts them). A store that does not exist and one of another merchant give the same `found: false`
  entry, never a 404. Codes as in the order quote (`SkuCodes`), open status from the same `Store.openAt` and the same
  window query. The SKU query joins exact (store, code) pairs and binds them with `createArrayOf`: never the joined
  `"{…}"` literal the UUID queries use, a code may hold a comma or a quote. **Never make this use case
  `@Transactional`**: it takes one of 4 permits (`app.cart-items`, `CartItemsLimits`, `LimitedReads`) before it opens its transaction, so a
  flood of cart pages holds at most 4 of the pool's 12 connections (imports 4, order quotes 2, so 2 stay free for the rest); no permit within 200 ms → 503
  `CART_ITEMS_BUSY` + `Retry-After: 1`. A slow read is cut off within about 2 s (a 500; cart-service treats any 5xx as unknown).
- **`internal-access` is checked only with ENFORCE**, in the code that builds the chain: a mistake stops a normal start and
  names the entry, never one with the switch below. The former `app.security.internal-clients` stops the start too.
- **`OMS_SECURITY_INTERNALMODE=OPEN` is an emergency switch with limits**: calls to `/internal` without a token pass again (a
  WARN at startup), but a token that is sent is still checked. It helps with a wrong client list; not with a wrong issuer
  or audience, nor with keys that cannot be loaded (then order-service must also stop sending its token: revert that change).
- **Member lock order** (every member write): the merchant row, then member rows one statement each in ascending
  lowercase-UUID-string order (`MemberLocks`; `UUID.compareTo` is not Postgres's order), targets `FOR NO KEY UPDATE`,
  the acting member `FOR SHARE` (`lockShared`: invite, revoke, accept's creator, edit and remove; it conflicts with a
  transfer or an edit of that member, not with the same member's other invites or edits). An invitation row is locked `FOR UPDATE` before any member row. Never lock the merchant row `FOR UPDATE`: it blocks the `FOR KEY SHARE` every
  member insert takes through its foreign key, and a transfer and an accept would deadlock. Decide on the rows **as
  locked** (`lock(id, merchant)` returns them), never on an earlier read. Member writes set `lock_timeout` 2 s.
- **Seller writes** lock only the acting member's row, before any store, product or collection row, and never a second
  member row. `lockSharedWithin` sets the 2 s `lock_timeout` for that statement and **puts the previous value back**, so
  the use case's own lock waits stay as they were. `timeout = 10` bounds how long a write can keep an OWNER from editing
  that member; a write that hits it is a 500, not `MEMBER_BUSY` and not 409.
- **The invitation code is a bearer secret**: only its SHA-256 (of the 43-character string) is stored; it travels only in
  a POST body or the 201; never in a path, query, log line or exception; the request, command and result objects redact
  `toString` (Spring MVC logs them at DEBUG). Its shape is checked by `InvitationCode.parse` only, never Bean Validation
  (Spring logs a failed `@Valid` with the rejected value at DEBUG; oms-core 1.3.1 no longer does). A malformed body is quoted in Jackson's parse error ("Unrecognized token
  '…'"), which `HandlerMethod` and `ExceptionHandlerExceptionResolver` log at DEBUG: `application.yaml` keeps both at INFO,
  also when `org.springframework.web` is at DEBUG. Never lower them (`EndpointAccessMatrixIT` sends an unquoted code).
- **Transfer, edit and remove never lock an invitation**: accept and revoke lock the invitation before any member row,
  so a writer that locks member rows and then an invitation could deadlock with them. A future "remove a member and
  revoke its invitations" must lock the invitations first.
- **Busy is classified by SQL state** (`MemberDbFailures`: 55P03, 40P01, 57014, `TransactionTimedOutException`), only
  in the member services and, in `SellerAccessGuard`, around the lock of the acting member's row: Spring reports a Postgres lock timeout as `UncategorizedSQLException`, not
  `CannotAcquireLockException`. Other endpoints keep their own handling.
- **Member user ids** go through `MemberUserIds` (oms-core `UserId.isValid` plus no unpaired surrogate): order-service
  dead-letters a snapshot with an unpaired surrogate, which oms-core's check (and so a token's `sub`) lets through.
- **Removing a member must delete its store rows in the same transaction**: every locking read builds a
  `MerchantMember`, whose constructor refuses a REMOVED member holding stores, so a forgotten delete makes every later lock
  of that row (republish included) a 500. Any new path that sets REMOVED does the same.
- **A rejoined MANAGER's old invitations count again**: accept re-checks U12 on the creator as it is now, and rejoin keeps
  the member id; a removed MANAGER invited back with the same stores makes its pending STAFF invitations (≤ 7 days old)
  acceptable again. Decided (Q7): accepted as is; the OWNER can revoke them.
- `merchant_member_stores` is the **current** set only (a removed or promoted member's rows are deleted);
  `updated_by_user_id` is the author of the last content change (a republish leaves it). No who-did-what history.
- `InventoryServiceClient` and `PromotionServiceClient` have only stub adapters (`infrastructure/client`: `checkItemDetail` returns `null`, the promotion client is empty) and no caller — don't rely on them.
- Debezium delivers at least once; anything consuming our events must be idempotent.
- SKU price rule (3-letter currency stored upper-case; price ≥ 0 with ≤ 2 decimals; VND whole đồng, BR-MER-01) lives in `ProductSku.normaliseForSale()` and runs from `StoreProduct.initState()`, after the store's currency was compared. Any new path that creates or changes SKUs must do both; `StoreProduct.replace()` (update-product) applies it to every SKU in the body, so a legacy SKU that breaks the rule, or is in another currency than the store's, must be corrected when the product is edited. Products read from the DB are not re-validated.
