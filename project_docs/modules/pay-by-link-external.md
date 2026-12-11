# Pay by Link External API (`/api/ext/v1`)

> **Status: contract agreed on 11.12.2026 and implemented.** The route to `/api/ext/` and the request limits of
> §9 live in the nginx configuration of the installation (`../guides/deployment_guide.md` §11.5): an
> installation without them serves the API on the service port only and without limits. Tasks — `../plan.md` («Внешний API Pay by Link»); decisions — `../decisions.md` Р-151, Р-152;
> points still to be confirmed by the customer — `../plan.md` («Проверить и подтвердить у заказчика»).
> Postman collection with example answers — `pbl/Pay-By-Link-External.postman_collection.json`.
> The portal's own API of the same service — `pay-by-link.md`; what differs from it — §10.

## 1. Purpose and Scope

The API lets a **merchant's own system** — a shop, a CRM, a billing system — issue payment links without a
person in the portal. The payer's side does not change: the payer opens `link`, presses Pay, pays on the
acquirer's page and lands on the portal's receipt (`pay-by-link.md` §5.5, §5.6).

| Version 1 does | Version 1 does not |
|:---|:---|
| create a link (§5.1) | capture a DMS hold, refund — staff do both in the portal |
| read one link, list links (§5.2, §5.3) | edit a link (amount, expiry, customer): cancel it and create a new one |
| cancel a link (§5.4) | notify the merchant of a payment (no webhook): the merchant polls, §7 |
| list the payments of a link (§5.5) | return the payer to the merchant's site: the payer sees the portal's receipt |
| ask the acquirer for a payment's status once (§5.6) | statistics, terminal checks, anything of other portal sections |

Money never moves through this API in version 1: a retry of any request here cannot charge or refund a card.

---

## 2. Quick Start

```mermaid
sequenceDiagram
    participant M as Merchant system
    participant A as auth
    participant P as pbl (/api/ext/v1)
    participant C as Payer
    M->>A: POST /api/v1/auth/token {clientId, clientSecret}
    A-->>M: 200 {token, expiresIn: 900}
    M->>P: POST /payment-links (Bearer, Idempotency-Key)
    P-->>M: 201 {id, link, status: ACTIVE}
    M->>C: sends link (SMS, e-mail, messenger)
    C->>P: opens link, pays on the acquirer's page
    loop until the link is COMPLETED, EXPIRED or CANCELED
        M->>P: GET /payment-links/{id}
        P-->>M: 200 {status, currentPaymentsCount, lastPaidAt}
    end
    M->>P: GET /payment-links/{id}/payments
    P-->>M: 200 payments with status, rrn, approvalCode
```

1.  A system administrator of the portal issues an **API client**: `clientId`, `clientSecret` (shown once)
    and the list of terminals the client may use (§4.1).
2.  The system exchanges them for a token that lives 15 minutes (§4.2) and keeps it until it expires.
3.  It creates a link with an `Idempotency-Key` (§5.1) and hands `link` to the payer.
4.  It learns the outcome by reading the link and its payments (§7).

---

## 3. Conventions

-   **Addresses.** The token — `POST /api/v1/auth/token`; everything else — under `/api/ext/v1`, on the
    portal's host. HTTPS only.
-   **Format.** JSON, UTF-8; a request with a body carries `Content-Type: application/json`.
-   **Time** — ISO-8601 instants in UTC: `2026-12-11T09:30:00Z`.
-   **Money** — a JSON number with at most two decimal places as written (`10.5`, `10.50`; `10.555` and
    `10.500` are refused). The currency is a separate field, three letters.
-   **Identifiers** of links and payments — UUID.
-   **Empty fields are `null`, not omitted.** Every field of an object is present in every answer.
-   **Unknown resource and someone else's resource answer the same — `404`** (§4.4). A request for a link or a
    payment that exists but is not the client's is journaled (`PAYMENT_LINK` or `TRANSACTION` / `READ` / `DENIED`);
    one for an id that does not exist is not.

| Header | Where | Meaning |
|:---|:---|:---|
| `Authorization: Bearer <token>` | every `/api/ext/v1` request | the token of §4.2 |
| `Idempotency-Key` | `POST /payment-links`, required | `[A-Za-z0-9._-]`, 1…64 characters; a UUID is the usual choice (§5.1.1) |
| `X-Trace-Id` | any request, optional | `[A-Za-z0-9._-]`, 1…64 characters; echoed in the answer. Without it the portal generates one and returns it in the same header. Name it when asking support about a request |
| `Retry-After` | answers `429` | seconds to wait |
| `Idempotent-Replayed: true` | answer to a repeated `POST /payment-links` | the link was created by an earlier request with this key |

### 3.1. Compatibility

Inside `/api/ext/v1` the portal may add: a field to an answer, an optional field or parameter to a request,
an endpoint, a value of `code` (§8). A client therefore **ignores fields it does not know** and treats a
status value it does not know as «not final, ask again later» — it does not fail on it and does not take it
for a payment. Anything else — a removed or renamed field, a new required field, a changed meaning — appears
only under `/api/ext/v2`.

---

## 4. Authentication and Access

### 4.1. The API Client

Issued in the portal by a system administrator (§11). It consists of:

| Part | What it is |
|:---|:---|
| `clientId` | public identifier, `mpc_` and 16 hex characters. Not a secret: it appears in logs and in the audit journal as the actor of everything the client does |
| `clientSecret` | 32 random bytes, base64url (43 characters). Shown **once**, when issued or replaced; the portal keeps only its SHA-256 and cannot show it again |
| company | the client belongs to one company |
| terminals | the terminals of that company the client may create links on — an explicit list, at least one. There is no «all terminals of the company» |
| DMS right | off unless the administrator turns it on; without it a `DMS` link is refused (§5.1) |

### 4.2. Get a Token

-   **Method:** `POST /api/v1/auth/token` — served by `auth`, no `Authorization` header.

**Request Body:**

```json
{
  "clientId": "mpc_3f2a9c1b7d4e5a60",
  "clientSecret": "pX0mW7c2Jk9ZrT4uVb1nQe8sYd3hLf6aGi5oNwRzAxE"
}
```

**Response:** `200 OK`

```json
{
  "token": "eyJhbGciOiJIUzI1NiJ9…",
  "tokenType": "Bearer",
  "expiresIn": 900
}
```

-   `expiresIn` — seconds the token lives, 900 by default (the portal's access-token lifetime).
-   There is no refresh token: when the token is about to expire, the system asks for a new one the same way.
-   **Keep the token until it expires** — ask for a new one shortly before `expiresIn` runs out or after a
    `401`, not before every call.

**Refusals:**

| HTTP | `code` | `message` | When |
|:---|:---|:---|:---|
| 400 | — | `clientId is required`, `clientSecret is required`, `clientId must be at most 64 characters`, `clientSecret must be at most 256 characters` | body validation |
| 429 | `TOO_MANY_ATTEMPTS` | `Too many login attempts. Please try again later.` | too many refused attempts from this address — the limit of the portal's sign-in (`auth.md` §4.1); `Retry-After` |
| 401 | `INVALID_CLIENT` | `Invalid client credentials` | unknown `clientId`, wrong secret or a revoked client — one answer for all three |

A wrong secret does **not** lock the client, however many times it is sent: `clientId` is not a secret, and a
lock would let anyone who knows it stop the merchant's integration. The secret is 256 random bits, so guessing
it is not what the limit is for; it only keeps a broken or hostile caller from loading the service.

### 4.3. Using the Token

Every `/api/ext/v1` request carries `Authorization: Bearer <token>`.

| Case | Answer |
|:---|:---|
| no token, a malformed or expired one | `401 Invalid or expired JWT token` — get a new token and repeat |
| the token of a portal user (any role) on `/api/ext/v1/**` | `403` |
| the token of an API client on any other address of the portal | `403` |

The last two rows are one rule kept in one place: **an API client's token is accepted on `/api/ext/v1/**`
and nowhere else, and nothing else is accepted there.**

### 4.4. What a Client Sees

A client sees and cancels **only the links it created itself**, and only while their terminal is in its
list. Links made by people in the portal or by another client of the same company are not visible to it,
and neither are their payments. For anything outside this scope the answer is `404`, the same as for an id
that does not exist — the API does not confirm that someone else's link exists.

The links belong to the client, not to its secret: replacing the secret (§4.5) keeps them.

### 4.5. Revocation and a New Secret

| Action in the portal | Effect |
|:---|:---|
| revoke the client | no new token; a token already issued is refused from the next request with `401`. The client's links stay in the portal and remain payable — cancel them in the portal if they must not be paid |
| remove a terminal from the client | links on it disappear from the client's scope (`404`) from the next request; they stay in the portal |
| replace the secret | the old secret gives no token from that moment; a token issued earlier lives out its 15 minutes. Deploy the new secret within that window to avoid a pause |

Revocation acts at once, without waiting for the token to expire, because the client, its terminals and its
DMS right are read from the database on every `/api/ext/v1` call — the same way an employee's terminals are
(`../../AGENTS.md` §6). The token itself is still verified without the database.

---

## 5. API Contracts (Endpoints)

| # | Endpoint | Section |
|:---|:---|:---|
| 1 | `POST /api/ext/v1/payment-links` — create a link | §5.1 |
| 2 | `GET /api/ext/v1/payment-links/{id}` — one link | §5.2 |
| 3 | `GET /api/ext/v1/payment-links` — list of links | §5.3 |
| 4 | `POST /api/ext/v1/payment-links/{id}/cancel` — cancel a link | §5.4 |
| 5 | `GET /api/ext/v1/payment-links/{id}/payments` — payments of a link | §5.5 |
| 6 | `POST /api/ext/v1/payments/{id}/refresh` — ask the acquirer for a payment's status | §5.6 |

### 5.1. Create Payment Link

-   **Method:** `POST /api/ext/v1/payment-links`
-   **Headers:** `Idempotency-Key` — required (§5.1.1).

**Request Body:**

```json
{
  "merchantOrderId": "ORDER-12345",
  "terminal": 17,
  "amount": 1500.50,
  "currency": "AZN",
  "description": "Payment for order #12345",
  "customer": {
    "fullName": "John Doe",
    "email": "test@test.com",
    "phone": "+994 50 977 18 84"
  },
  "paymentType": "SMS",
  "usageType": "SINGLE",
  "expiresAt": "2026-12-12T09:30:00Z",
  "metadata": {
    "campaign": "winter_sale"
  }
}
```

| Field | Rules |
|:---|:---|
| `terminal` | required, the portal's terminal id from the client's list (§4.1). The terminal must be active and ready to take payments |
| `amount` | required, > 0, at most two decimal places as written and at most 17 integer digits |
| `currency` | required, exactly 3 characters |
| `paymentType` | required. `SMS` — the card is charged at once. `DMS` — the amount is held and charged later by staff in the portal; needs the client's DMS right and a terminal that allows DMS |
| `usageType` | required. `SINGLE` — one payment. `MULTIPLE` — up to `maxPayments` payments |
| `maxPayments` | required and > 0 for `MULTIPLE`; ignored for `SINGLE` |
| `merchantOrderId` | optional, the merchant's own order number, at most 255 characters. Not unique: two links may carry the same one. The list can be filtered by it (§5.3) |
| `description` | optional, at most 255 characters; the payer sees it on the payment page |
| `customer` | optional, `SINGLE` links only — on a `MULTIPLE` link it is refused. `fullName` — at most 255 characters; `email` — a valid address, at most 255; `phone` — an Azerbaijani number: `+994`, `994` or `0` and 9 digits, spaces, dashes and brackets allowed, returned as `+994XXXXXXXXX` |
| `expiresAt` | optional. Omitted — the link lives 24 hours. Supplied — in the future and at most 90 days from now |
| `metadata` | optional JSON object of the merchant's own data, returned as is; at most 4096 bytes when serialized |

**Response:** `201 Created` — the link (§6.1). A repeated request with the same key answers `201` with the
same link and the header `Idempotent-Replayed: true`.

**Refusals** (checked in this order):

| HTTP | `code` | `message` | When |
|:---|:---|:---|:---|
| 400 | — | the message of the failed field, as in `pay-by-link.md` §5.1; `Invalid request payload format or parameter value` | body validation, one message per answer; malformed JSON, unknown `paymentType` / `usageType` |
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | `Idempotency-Key header is required: 1 to 64 characters of A-Z, a-z, 0-9, dot, underscore, dash` | the header is absent or of another form |
| 400 | — | `metadata must be at most 4096 bytes` | |
| 403 | `TERMINAL_NOT_ALLOWED` | `Access denied to terminal: <id>` | the terminal is not in the client's list — or does not exist, the answer is the same. Checked before a replay: a repeated request for a terminal since removed from the list gets this answer, not the link |
| 409 | `IDEMPOTENCY_KEY_REUSED` | `Idempotency-Key was already used with a different request` | the key belongs to a link created from other field values. Not to be retried: send a new key |
| 403 | `DMS_NOT_ALLOWED` | `You are not allowed to create DMS links` | `DMS` by a client without the right. The right is read from the database on every call, not from the token: granted or withdrawn, it acts at once |
| 400 | — | `terminal <id> is blocked and cannot take new payments; unblock it or use another terminal` | the terminal is blocked in the portal |
| 400 | — | `DMS links are not allowed on terminal <id>; …` | `DMS` on a terminal that does not allow it |
| 400 | — | the terminal and credentials texts of `pay-by-link.md` §6 | the terminal is not fully set up in the portal: the request is correct, the portal's administrator has to finish the setup |
| 400 | — | `customer can only be set on a single-use link`, `customer.phone must be an Azerbaijani number: +994 and 9 digits` | |
| 400 | — | `expiresAt must be in the future`, `expiresAt must not be later than <instant>: …` | |

**Audit journal:** `PAYMENT_LINK` / `CREATE`, actor — the `clientId`. A replayed request writes nothing. Refusals:
a terminal outside the list — `TERMINAL` / `READ` / `DENIED`; `DMS` without the right — `PAYMENT_LINK` / `CREATE` /
`DENIED`.

#### 5.1.1. Idempotency

A network failure can hide the answer to a creation request: the system does not know whether the link
exists. With the key it simply sends the same request again.

| Case | Answer |
|:---|:---|
| first request with this key | `201`, a new link |
| the same key, the same field values — at any later time, also while the first request is still running | `201`, the link created the first time, in its **current** state, `Idempotent-Replayed: true`. Nothing new is created and no rule is checked again: a link whose terminal was blocked since is still returned |
| the same key, other field values | `409 IDEMPOTENCY_KEY_REUSED`, nothing is created |

-   The key is the client's own: two clients may use equal keys.
-   «The same field values» compares the parsed body — amounts as numbers, the phone as normalised; key
    order and whitespace do not matter. An omitted field and the same field sent as `null` are equal.
-   A key is remembered as long as its link exists, that is without a time limit.
-   One order — one key. A key built from a constant returns the first link to every later order, which
    is why a mismatch of the body is refused instead of being answered with that link.

### 5.2. Get Payment Link

-   **Method:** `GET /api/ext/v1/payment-links/{id}`
-   **Response:** `200 OK`, the link (§6.1). A plain read: the acquirer is not asked (§7).
-   **Refusals:** `400 Parameter 'id' has an invalid value` (not a UUID); `404 Payment link not found: <id>`
    (§4.4).

### 5.3. List Payment Links

-   **Method:** `GET /api/ext/v1/payment-links`
-   **Query Parameters:**

| Parameter | Default | Meaning |
|:---|:---|:---|
| `page` | `0` | page number; a negative one is read as `0` |
| `size` | `20` | page size, clamped to `1…200` |
| `terminal` | — | the portal's terminal id; a terminal outside the client's list gives an empty page, not a refusal |
| `status` | — | exactly `ACTIVE`, `EXPIRED`, `COMPLETED`, `CANCELED` or `SUSPENDED`; anything else — `400 Parameter 'status' has an invalid value` |
| `merchantOrderId` | — | exact match, case-sensitive; at most 255 characters |

-   **Ordering:** `createdAt DESC, id DESC`.

**Response:** `200 OK`

```json
{
  "content": [ { "id": "550e8400-e29b-41d4-a716-446655440000", "status": "COMPLETED", "…": "the link, §6.1" } ],
  "totalElements": 1,
  "totalPages": 1,
  "size": 20,
  "number": 0
}
```

Each element of `content` is the full link of §6.1 — the same object as in §5.1 and §5.2.

### 5.4. Cancel Payment Link

-   **Method:** `POST /api/ext/v1/payment-links/{id}/cancel`, no body.
-   **Response:** `200 OK`, the link (§6.1) with `status: CANCELED`.

| Link status before | Result |
|:---|:---|
| `ACTIVE`, `EXPIRED` | becomes `CANCELED` |
| `CANCELED` | `200`, nothing changes — the request may be repeated safely |
| `COMPLETED` | `400 LINK_NOT_CANCELABLE`: the link is paid. A payment is undone by a refund in the portal, not by cancelling the link |
| `SUSPENDED` | `400 LINK_NOT_CANCELABLE`: the link's terminal is blocked in the portal, and the link returns to `ACTIVE` when the terminal is unblocked. It cannot be cancelled until then |

**Cancelling stops new payers, not one who is already paying.** A payer who pressed Pay before the
cancellation is on the acquirer's page with an open order and can still finish. Such a payment is real: it
appears in §5.5, and a single-use link then becomes `COMPLETED`. After cancelling a link whose payer may
have been in the middle of a payment, read its payments (§5.5) before treating the order as unpaid.

A cancelled link cannot be reactivated through this API; create a new one.

**Refusals:**

| HTTP | `code` | `message` | When |
|:---|:---|:---|:---|
| 400 | — | `Parameter 'id' has an invalid value` | not a UUID |
| 404 | — | `Payment link not found: <id>` | §4.4 |
| 400 | `LINK_NOT_CANCELABLE` | names the status and the reason | the table above |
| 409 | `LINK_LOCKED` | `The resource is being changed by another request, please retry` | a payer is opening the link or its payment is being checked at this moment. Nothing was changed: repeat in a second |

**Audit journal:** `PAYMENT_LINK` / `CANCEL`, actor — the `clientId`.

### 5.5. List Payments of a Link

-   **Method:** `GET /api/ext/v1/payment-links/{id}/payments`
-   **Query Parameters:** `page` (default `0`), `size` (default `20`, clamped to `1…200`); `status` — exactly
    one of the payment statuses of §6.2, anything else — `400 Parameter 'status' has an invalid value`.
-   **Ordering:** `createdAt DESC, id DESC`.
-   **Response:** `200 OK`, the page envelope of §5.3 with payments (§6.2) in `content`. A plain read: the
    acquirer is not asked.
-   **Refusals:** `400 Parameter 'id' has an invalid value`; `404 Payment link not found: <id>` (§4.4).

Every press of the Pay button is a payment attempt and appears here, paid or not. For «was it paid» filter
by `status=SUCCESS`.

### 5.6. Refresh a Payment

-   **Method:** `POST /api/ext/v1/payments/{id}/refresh`, no body. `{id}` — the payment's UUID from §5.5.
-   **Behaviour:** for a payment in `PENDING` or `AUTHORIZED` the acquirer is asked **once** and the answer
    is stored; the link's counters and status follow (§6.1). For a payment in any other status the stored
    state is returned and the acquirer is not asked. The request moves no money and may be repeated.
-   **Response:** `200 OK`, the payment (§6.2).
-   **When to use:** when the outcome is needed now and not in a few minutes (§7). It is not a way to poll:
    the limit of §9 is lower than for reads.

**Refusals:**

| HTTP | `code` | `message` | When |
|:---|:---|:---|:---|
| 400 | — | `Parameter 'id' has an invalid value` | not a UUID |
| 404 | — | `Payment not found: <id>` | §4.4 |
| 409 | `LINK_LOCKED` | `The resource is being changed by another request, please retry` | the payment's link is being changed at this moment; nothing was asked, repeat in a second |
| 429 | `RATE_LIMITED` | §9 | |
| 503 | `ACQUIRER_UNAVAILABLE` | `The acquirer did not answer; the payment is unchanged. Try again in a minute.` | the acquirer did not answer, refused the status request or is switched off by the circuit breaker. The payment is exactly as it was |
| 400 | — | the terminal and credentials texts of `pay-by-link.md` §6 | the terminal is not fully set up in the portal; the acquirer was not asked |

---

## 6. Objects

### 6.1. Payment Link

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "merchantOrderId": "ORDER-12345",
  "terminal": 17,
  "amount": 1500.50,
  "currency": "AZN",
  "description": "Payment for order #12345",
  "customer": {
    "fullName": "John Doe",
    "email": "test@test.com",
    "phone": "+994509771884"
  },
  "paymentType": "SMS",
  "usageType": "SINGLE",
  "maxPayments": null,
  "currentPaymentsCount": 0,
  "status": "ACTIVE",
  "link": "https://pay.example.az/api/v1/payment-links/550e8400-e29b-41d4-a716-446655440000/open",
  "metadata": {
    "campaign": "winter_sale"
  },
  "expiresAt": "2026-12-12T09:30:00Z",
  "lastPaidAt": null,
  "createdAt": "2026-12-11T09:30:00Z"
}
```

-   `link` — the address to give the payer. It needs no token and is safe to send by SMS, e-mail or messenger.
-   `currentPaymentsCount` — how many payments the link has taken: its payments in `SUCCESS`, `REFUNDED`
    and `PARTIALLY_REFUNDED`. A refund does not lower it and does not free a place: a link allowed 3
    payments takes 3 over its lifetime.
-   `lastPaidAt` — when the newest of those payments was started; `null` — the link was never paid.
-   `customer` — `null` when the link has no customer; inside it an empty field is `null`.
-   `maxPayments` — `null` on a `SINGLE` link.

| `status` | Meaning | Final |
|:---|:---|:---|
| `ACTIVE` | can be paid | no |
| `COMPLETED` | a `SINGLE` link is paid, or a `MULTIPLE` link took `maxPayments` payments | yes |
| `EXPIRED` | `expiresAt` has passed. The status is set by a sweep every 5 minutes, so a link may read `ACTIVE` for a few minutes after `expiresAt`; the payer is refused from the exact moment regardless | yes — except a payment started before the expiry (§5.4 describes the same case for a cancellation) |
| `CANCELED` | cancelled through this API or in the portal | the same exception; staff may also reactivate it in the portal |
| `SUSPENDED` | the link's terminal is blocked in the portal; the link returns to `ACTIVE` when it is unblocked | no |

A `DMS` link stays `ACTIVE` while its payment is only a hold (`AUTHORIZED`): it becomes `COMPLETED` when
staff capture the hold in the portal.

### 6.2. Payment

One press of the Pay button — one payment (the portal calls it a transaction).

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440001",
  "paymentLinkId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "SUCCESS",
  "amount": 1500.50,
  "capturedAmount": null,
  "refundedAmount": 0,
  "currency": "AZN",
  "cardLast4": "3689",
  "rrn": "629677123123",
  "approvalCode": "629677",
  "providerOrderId": "1234567",
  "failureReason": null,
  "createdAt": "2026-12-11T09:41:00Z"
}
```

-   `amount` — the amount the payer agreed to; it does not change after a capture or a refund.
-   `capturedAmount` — `DMS` only: how much was actually charged when the hold was captured; may be less
    than `amount`. `null` for `SMS` and for a hold not captured yet.
-   `refundedAmount` — how much staff refunded in the portal; `0` when nothing.
-   `cardLast4` — the last four digits of the card, nothing more; `null` until the payer entered a card.
-   `rrn`, `approvalCode` — the bank's references of the payment, for reconciliation with the bank; `null`
    until the acquirer returned them.
-   `providerOrderId` — the order number at the acquirer; the same number is in the provider's statement.
-   `failureReason` — the acquirer's reason, `FAILED` only.
-   The payer's IP address and browser are not part of this API.

| `status` | Meaning | Money taken |
|:---|:---|:---|
| `PENDING` | the payer pressed Pay; the outcome is not known yet. Unpaid attempts stay here until the acquirer closes the order, an abandoned one becomes `FAILED` after 24 hours | no |
| `AUTHORIZED` | `DMS`: the amount is held on the card, not charged. Staff capture it in the portal; a hold the bank released by itself becomes `FAILED` | **no** — do not ship on a hold unless that is the merchant's own rule |
| `SUCCESS` | paid | yes: `capturedAmount` for `DMS`, `amount` for `SMS` |
| `FAILED` | declined, abandoned or expired; see `failureReason` | no |
| `PARTIALLY_REFUNDED` | paid, part of it refunded: `refundedAmount` | yes, less the refund |
| `REFUNDED` | paid and refunded in full | returned |

**The payment took place** — `SUCCESS`, `PARTIALLY_REFUNDED` or `REFUNDED`. **Goods may be released** on
`SUCCESS`.

---

## 7. Learning That a Link Was Paid

The acquirer does not notify the portal of a payment, and the portal does not notify the merchant (version 1
has no webhook). A payment's status changes in the portal when one of three things happens:

| What | When |
|:---|:---|
| the payer returns from the acquirer's page to the receipt | at once — the usual case |
| the background reconciliation asks the acquirer | every 2 minutes, for attempts older than 2 minutes; under load later |
| the merchant's system calls §5.6 | at once |

So a read (§5.2, §5.5) shows the payment **at once if the payer came back to the receipt, and within a few
minutes if the payer closed the page right after paying**. The delay is not guaranteed.

Recommended:

-   **Single-use link.** Read the link (§5.2) no more often than once in 10 seconds while the order is
    waiting. `COMPLETED` — paid; `EXPIRED` or `CANCELED` — check the payments once (§5.5) and close the order.
    Stop reading after `expiresAt` plus 10 minutes.
-   **Multi-use link.** Read the payments with `status=SUCCESS` (§5.5); `currentPaymentsCount` of the link
    shows whether anything changed since the last read.
-   **The customer says «I have paid» and the link still reads `ACTIVE`.** Take the newest payment of the
    link (§5.5) and refresh it once (§5.6).
-   **Refunds** are made by staff in the portal and show in the payment (`refundedAmount`, status). The link
    stays `COMPLETED` after a refund.

---

## 8. Error Handling

Every refusal is the portal's `ErrorResponse`:

```json
{
  "timestamp": "2026-12-11T09:30:00Z",
  "status": 409,
  "error": "Conflict",
  "message": "Idempotency-Key was already used with a different request",
  "path": "/api/ext/v1/payment-links",
  "code": "IDEMPOTENCY_KEY_REUSED"
}
```

-   **Decide by the HTTP status and by `code`, never by the text of `message`**: the text is for a person and
    may be reworded.
-   `code` is absent where the tables of §4 and §5 show «—»: there the status alone says what to do.

| HTTP | Meaning for a program | Repeat the same request? |
|:---|:---|:---|
| 400 | the request is wrong or breaks a rule; `message` names the field or the rule | no — fix it |
| 401 | no token, expired, or the client is revoked | after getting a new token; `INVALID_CLIENT` from §4.2 — no |
| 403 | the client may not do this: `TERMINAL_NOT_ALLOWED`, `DMS_NOT_ALLOWED`, a token on the wrong address | no |
| 404 | no such link or payment for this client; unknown address | no |
| 405, 415 | wrong method (`Allow` names the right one); the body is not `application/json` | no |
| 409 `LINK_LOCKED` | the link is busy for a moment | yes, in a second |
| 409 `IDEMPOTENCY_KEY_REUSED` | the key belongs to another request | no — new key |
| 429 `RATE_LIMITED`, `TOO_MANY_ATTEMPTS` | too many requests | yes, after `Retry-After` seconds |
| 500 | the portal failed | yes, with the same `Idempotency-Key` for a creation; if it persists — support, with `X-Trace-Id` |
| 503 `ACQUIRER_UNAVAILABLE` | the acquirer is unavailable; nothing changed | yes, in a minute |
| no answer (timeout, dropped connection) | unknown whether the request arrived | yes: every request of version 1 is safe to repeat — a creation because of its key, the rest by their nature |

| `code` | HTTP | Where |
|:---|:---|:---|
| `INVALID_CLIENT` | 401 | §4.2 |
| `TOO_MANY_ATTEMPTS` | 429 | §4.2 |
| `IDEMPOTENCY_KEY_REQUIRED` | 400 | §5.1 |
| `IDEMPOTENCY_KEY_REUSED` | 409 | §5.1 |
| `TERMINAL_NOT_ALLOWED` | 403 | §5.1 |
| `DMS_NOT_ALLOWED` | 403 | §5.1 |
| `LINK_NOT_CANCELABLE` | 400 | §5.4 |
| `LINK_LOCKED` | 409 | §5.4, §5.6 |
| `RATE_LIMITED` | 429 | §9 |
| `ACQUIRER_UNAVAILABLE` | 503 | §5.6 |

---

## 9. Limits

The numbers are the defaults proposed for the first version; they are confirmed with the customer before
production (`../plan.md`). The request limits of the first two rows are enforced by nginx, not by the services
(`../guides/deployment_guide.md` §11.5), and are counted **per client address**: nginx does not read the token,
and a limit keyed by the token could be escaped by asking for a new one. Two clients behind one address share
a limit. The `429` of these two rows is answered by nginx: it has the `ErrorResponse` body with
`code: RATE_LIMITED` and `Retry-After`, and no `X-Trace-Id`.

| Limit | Default | Over the limit |
|:---|:---|:---|
| requests to `/api/ext/v1` per client address | 120 per minute | `429 RATE_LIMITED`, `Retry-After` |
| of them, §5.6 refreshes per client address | 20 per minute | the same |
| refused token requests per address | the sign-in limit of the portal: 10 in 15 minutes | `429 TOO_MANY_ATTEMPTS`, `Retry-After` |
| page size | 200 | clamped, not refused |
| `metadata` | 4096 bytes | `400` |
| link lifetime | 90 days | `400` |

A system that keeps its token (§4.2) and reads a link once in 10 seconds (§7) stays far below these numbers.

---

## 10. Differences from the Portal API

For the developers of the portal: the external contract is a separate, narrower surface over the same
`PaymentLinkService`, not the portal's endpoints under another address.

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

## 11. Portal Side

What the implementation adds; the exact contracts go to the documents of their modules together with the code
(`../../AGENTS.md` §2). **Implemented:** the role and its path rule, the token (§4.2) and client management —
`auth.md` §4.1.9, §4.3; the six endpoints of §5 in `pbl` (`ExternalPaymentLinkController`, `ExternalLinkService`);
the «API clients» screen of the portal (`../guides/admin_guide.md` §11); the nginx route and limits
(`../guides/deployment_guide.md` §11.5).

-   **Role.** `API_CLIENT` joins `Role`. A new role is not closed by default here: the read set of `pbl` is
    every role (`PaymentLinkService.READ_ROLES`), its scope narrows only an employee (`TerminalScope`), and
    in `ecom` any role with a company other than an employee gets the whole company's statement
    (`EcomScopeService`). The rule of §4.3 is therefore enforced by path, in `common`, next to
    `PublicEndpoints` and read by the same two layers — not left to the role sets of each service.
-   **Token.** `auth` issues an ordinary access token: `sub` — the `clientId`, `role` — `API_CLIENT`,
    `companyId`, `dmsLinks` when the client has the right. The other services verify it as they verify a
    user's token, without the database. `/api/v1/auth/**` is already public — `PublicEndpoints` does not change.
-   **Data, owned by `auth`:** `api_clients` (client id, SHA-256 of the secret, company, name, DMS right,
    status, who issued it and when) and `api_client_terminals`. `pbl` reads both for the scope of §4.4 with one
    query — on every call, and once more inside the access gate of `PaymentLinkService` when the call creates,
    cancels or refreshes (`TerminalScope`). `payment_links` carries the creating client, the idempotency key and
    the hash of the request, with a unique index on the client and the key.
-   **No second set of rules.** Creation, cancellation and the status poll go through `PaymentLinkService`, the
    same methods the portal calls; `ExternalLinkService` adds only what the portal does not have — own links
    only, the replay by key, `404` for another's resource. Inside the services the role is closed too:
    `TerminalScope` narrows a client to its terminals, `ecom` refuses it.
-   **Client management** — `SYSTEM_ADMIN` only, `/api/v1/api-clients` in `auth` (`auth.md` §4.3): issue (the
    secret is in the answer once), list, change the name, terminals and DMS right, replace the secret, revoke.
    The screen «API clients» of the portal shows the secret once, together with the portal's terminal ids the
    merchant puts into `terminal`.
-   **Audit journal.** Issue, change, new secret and revocation of a client — entity `API_CLIENT`; a refused
    token request — `AUTH` / `LOGIN` / `DENIED` with the `clientId` as the login. A granted token is not
    journaled, like a refresh of a user's session. Links created and cancelled by a client are journaled as
    today, with the `clientId` as the actor. The dictionary — `../guides/technical_handover.md` §4.4.
-   **nginx.** A route `/api/ext/` to `pbl` and the request limits of §9, answering in the `ErrorResponse`
    format — `../guides/deployment_guide.md` §11.5. The services do not limit requests themselves.

---

## 12. Known Limitations of Version 1

-   **No webhook.** The outcome is read, not pushed (§7); a payment by a payer who did not return to the
    receipt is seen with a delay of minutes.
-   **A cancelled or expired link can still be paid** by a payer who pressed Pay before that moment (§5.4).
-   **A `SUSPENDED` link cannot be cancelled** until its terminal is unblocked (§5.4).
-   **No capture and no refund.** A `DMS` link created through the API is captured by staff in the portal;
    a hold nobody captures stays `AUTHORIZED` until the bank releases it.
-   **Refunds and reversals made outside the portal** — at the bank or at the acquirer — are not reflected in
    a payment (`../../AGENTS.md` §10).
-   **A single-use link whose payer left the acquirer's page** cannot be opened again until the acquirer
    closes the order — up to 10 minutes; the payer sees «try later».
-   **Simultaneous payments of the last place of a multi-use link** can exceed `maxPayments` by the number
    of those payments.
-   **Replacing the secret has no overlap:** the old secret stops giving tokens at once (§4.5).
-   **Request limits are per address, not per client** (§9): two clients behind one address share a limit.
