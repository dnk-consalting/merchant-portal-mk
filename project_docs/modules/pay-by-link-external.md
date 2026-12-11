# Pay by Link External API (`/api/ext/v1`) — Portal Side

> **The contract itself — `../public/pay-by-link-api.md`.** The portal shows that file to merchants on the
> «Documentation» page, so it says nothing about the implementation; «contract §N» below is a section of it.
> This document is for the developers of the portal: what differs from the portal's own API (`pay-by-link.md`)
> and what the implementation adds.
>
> **Status: contract agreed on 11.12.2026 and implemented.** The route to `/api/ext/` and the request limits
> live in the nginx configuration of the installation (`../guides/deployment_guide.md` §11.5): an
> installation without them serves the API on the service port only and without limits. Tasks — `../plan.md`
> («Внешний API Pay by Link»); decisions — `../decisions.md` Р-151, Р-152; points still to be confirmed by the
> customer — `../plan.md` («Проверить и подтвердить у заказчика»). Postman collection with example answers —
> `pbl/Pay-By-Link-External.postman_collection.json`.

## 1. Differences from the Portal API

The external contract is a separate, narrower surface over the same `PaymentLinkService`, not the portal's
endpoints under another address.

| Topic | Portal API (`pay-by-link.md`) | External API |
|:---|:---|:---|
| caller | a person: login, password, second factor | a program: `clientId` and `clientSecret` |
| role | five user roles | `API_CLIENT`, valid on `/api/ext/v1/**` only |
| visibility | the terminals of the company (an employee — assigned ones) | links the client created, on its terminals |
| another's resource | `403`, journaled | `404` |
| create | a repeat creates a second link | `Idempotency-Key` required |
| empty fields | omitted in one link, `null` in lists | always `null` |
| list rows | a summary without counters | the full link |
| link fields | `rid`, `refundedPaymentsCount` | absent |
| card | the mask as stored | last four digits |
| payer's IP and browser, customer fields, `ridByMerchant`, `statusHistory`, `actions` in a payment | present | absent |
| payments of a link | an array without pages | pages, `status` filter |
| status poll | `GET …/status`, by UUID or provider order id | `POST …/refresh`, by UUID |
| acquirer silent on a poll | `400 Order status check failed` | `503 ACQUIRER_UNAVAILABLE` |
| cancel | `PATCH` with `status` | `POST …/cancel`; no reactivation |
| edit, capture, refund, resolve-outcome, statistics, terminal check | present | absent |
| `code` in a refusal | on refusals a screen translates | on every refusal a program must tell apart |

Fields that both contracts expose keep one name and one meaning (`currentPaymentsCount`, `lastPaidAt`,
`capturedAmount`, …): support reads both documents.

---

## 2. Portal Side

What the implementation adds; the exact contracts go to the documents of their modules together with the code
(`../../AGENTS.md` §2). **Implemented:** the role and its path rule, the token (contract §4.2) and client
management — `auth.md` §4.1.9, §4.3; the six endpoints of contract §5 in `pbl` (`ExternalPaymentLinkController`,
`ExternalLinkService`); the «API clients» screen of the portal (`../guides/admin_guide.md` §11); the nginx route
and limits (`../guides/deployment_guide.md` §11.5).

-   **Role.** `API_CLIENT` joins `Role`. A new role is not closed by default here: the read set of `pbl` is
    every role (`PaymentLinkService.READ_ROLES`), its scope narrows only an employee (`TerminalScope`), and
    in `ecom` any role with a company other than an employee gets the whole company's statement
    (`EcomScopeService`). The rule of contract §4.3 is therefore enforced by path, in `common`, next to
    `PublicEndpoints` and read by the same two layers — not left to the role sets of each service.
-   **Token.** `auth` issues an ordinary access token: `sub` — the `clientId`, `role` — `API_CLIENT`,
    `companyId`, `dmsLinks` when the client has the right. The other services verify it as they verify a
    user's token, without the database. `/api/v1/auth/**` is already public — `PublicEndpoints` does not change.
-   **Data, owned by `auth`:** `api_clients` (client id, SHA-256 of the secret, company, name, DMS right,
    status, who issued it and when) and `api_client_terminals`. `pbl` reads both for the scope of contract §4.4
    with one query — on every call, and once more inside the access gate of `PaymentLinkService` when the call
    creates, cancels or refreshes (`TerminalScope`). This is why revocation, a removed terminal and the DMS right
    act at once (contract §4.5) — the same way an employee's terminals do (`../../AGENTS.md` §6).
    `payment_links` carries the creating client, the idempotency key and the hash of the request, with a unique
    index on the client and the key.
-   **No second set of rules.** Creation, cancellation and the status poll go through `PaymentLinkService`, the
    same methods the portal calls; `ExternalLinkService` adds only what the portal does not have — own links
    only, the replay by key, `404` for another's resource. Inside the services the role is closed too:
    `TerminalScope` narrows a client to its terminals, `ecom` refuses it.
-   **Client management** — `SYSTEM_ADMIN` only, `/api/v1/api-clients` in `auth` (`auth.md` §4.3): issue (the
    secret is in the answer once), list, change the name, terminals and DMS right, replace the secret, revoke.
    The screen «API clients» of the portal shows the secret once, together with the portal's terminal ids the
    merchant puts into `terminal`.
-   **nginx.** A route `/api/ext/` to `pbl` and the request limits of contract §9, answering in the
    `ErrorResponse` format — `../guides/deployment_guide.md` §11.5. The services do not limit requests themselves.

---

## 3. Audit Journal

The contract tells the merchant only that an action is recorded; the entries are these. The dictionary —
`../guides/technical_handover.md` §4.4.

| Event | Entry |
|:---|:---|
| link created (contract §5.1) | `PAYMENT_LINK` / `CREATE`, actor — the `clientId`. A replayed request writes nothing |
| creation on a terminal outside the client's list | `TERMINAL` / `READ` / `DENIED` |
| `DMS` link by a client without the right | `PAYMENT_LINK` / `CREATE` / `DENIED` |
| link cancelled (contract §5.4) | `PAYMENT_LINK` / `CANCEL`, actor — the `clientId` |
| a link or a payment that exists but is not the client's (contract §3, §4.4) | `PAYMENT_LINK` or `TRANSACTION` / `READ` / `DENIED`; an id that does not exist is not journaled |
| client issued, changed, given a new secret, revoked | entity `API_CLIENT` |
| refused token request (contract §4.2) | `AUTH` / `LOGIN` / `DENIED` with the `clientId` as the login. A granted token is not journaled, like a refresh of a user's session |

---

## 4. Limits

The numbers of contract §9 are the defaults proposed for the first version; they are confirmed with the customer
before production (`../plan.md`). The request limits of its first two rows are enforced by nginx, not by the
services (`../guides/deployment_guide.md` §11.5), and are counted per client address: nginx does not read the
token, and a limit keyed by the token could be escaped by asking for a new one. Their `429` is answered by nginx,
which is why it carries no `X-Trace-Id`.

---

## 5. What the Contract Leans On

The contract does not cite the portal's documents; where it repeats their rules, the source is here.

| Contract | Source |
|:---|:---|
| §1, the payer's side: payment page and receipt | `pay-by-link.md` §5.5, §5.6 |
| §4.2, the limit of refused token requests | `auth.md` §4.1 |
| §5.1, the message of a failed field | `pay-by-link.md` §5.1 |
| §5.1, §5.6, «what is missing in the terminal's setup» | the terminal and credentials texts of `pay-by-link.md` §6 |
| §5.6, the acquirer «did not answer» | also the open circuit breaker to the acquirer |
| §10, refunds and reversals made outside the portal | `../../AGENTS.md` §10 |

A change to the contract goes to `../public/pay-by-link-api.md` in plain words for a merchant: no class names,
no service names, no references to the portal's documents, no Mermaid and no HTML — the page does not render them.
