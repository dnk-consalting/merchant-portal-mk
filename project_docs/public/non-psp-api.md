# Client-side integration

## Revision history

| Version | Author | Date | Description |
| --- | --- | --- | --- |
| **0.1.1** | Vladislav Popov | 20.10.2022 | Document created |
| **0.1.2** | Vladislav Popov | 05.01.2023 | Transaction details method updated |
| **0.1.3** | Vladislav Popov | 28.12.2023 | Fields required by the Visa Secure update added to requests |

---

## 1. Overview

This document describes client-side integration with the TXPG E-Commerce module.

The address of the test environment and the Basic auth login and password are issued by MilliKart.

---

## 2. Authentication

All operations require authentication. HTTP Basic authentication is supported: the token is formed from the composite login and the password, separated by a colon (`:`).

---

## 3. Errors

If an error occurs while a request is processed, a response of the following form is returned:

```json
{
  "errorCode": "error code value",
  "errorDescription": "Error Description value"
}
```

Where:

| Field | Type | Description |
| --- | --- | --- |
| `errorCode` | String | Error code |
| `errorDescription` | String | Error description |

---

## 4. Transaction flow

### 4.1 NON-PSP transaction flow (common payment)

1. Send the create order request (5.1). If the response is successful (not an error response, see section 3), go to step 2.
2. Redirect the client to the URL built from the values of the create order response (step 1). URL sample:

    ```text
    {{order.hppUrl}}/?id={{order.id}}&password={{order.password}}
    ```

3. After the transaction is completed on the processing center (PC) side, the client is redirected to the **redirect (callback) URL** with several transaction fields, described below. The transaction flow is complete.

    Callback URL sample:

    ```text
    {{callback.url}}?ID=1234&PASSWORD=r421was123wa&STATUS=FullyPaid
    ```

> The value of the **STATUS** parameter can be temporary, so verify the transaction status with a **Transaction details** request (5.8).

### 4.2 NON-PSP payment flow with card saving

1. Send the NON-PSP card save create order request (5.2). If the response is successful (not an error response, see section 3), go to step 2.
2. Redirect the client to the URL built from the values of the create order response (step 1). URL sample:

    ```text
    {{order.hppUrl}}/?id={{order.id}}&password={{order.password}}
    ```

3. After the transaction is completed on the processing center (PC) side, the client is redirected to the **redirect (callback) URL** with several transaction fields, described below. The transaction flow is complete.

    Callback URL sample:

    ```text
    {{callback.url}}?ID=1234&PASSWORD=r421was123wa&STATUS=FullyPaid&TOKENID=1234
    ```

    > Here `TOKENID` is the calculated token value for a token payment.

> The value of the **STATUS** parameter can be temporary, so verify the transaction status with a **Transaction details** request (5.8).

### 4.3 Recurring payment flow (no CVV2 and no 3-D Secure checks)

1. Send the recurring payment create order request (5.3). If the response is successful (not an error response, see section 3), go to step 2.
2. Send the set source token request (5.4). If the response is successful (not an error response, see section 3), go to step 3.
3. Send the execute transaction request (5.5). If the response is successful (not an error response, see section 3), the transaction is complete.

### 4.4 NON-PSP P2P transaction flow (card to card)

1. Send the card-to-card create order request (5.9). If the response is successful (not an error response, see section 3), go to step 2.
2. Redirect the client to the URL built from the values of the create order response (step 1). URL sample:

    ```text
    {{order.hppUrl}}/?id={{order.id}}&password={{order.password}}
    ```

3. After the transaction is completed on the processing center (PC) side, the client is redirected to the **redirect (callback) URL** with several transaction fields, described below. The transaction flow is complete.

    Callback URL sample:

    ```text
    {{callback.url}}?ID=1234&PASSWORD=r421was123wa&STATUS=FullyPaid
    ```

> The value of the **STATUS** parameter can be temporary, so verify the transaction status with a **Transaction details** request (5.8).

---

## 5. Request and response samples

### 5.1 Create order: SMS common payment

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `https://test.millikart.az:8083` | `/order` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

> At least one of `mobilePhone`, `homePhone` or `workPhone` must be provided, by either the client or the merchant.
> A phone sent in the request is shown on the payment page, and the client cannot edit it.
> If none is sent, the client has to enter one on the payment page to complete the payment.

**Request body**

```json
{
  "order": {
    "typeRid": "Order_SMS",
    "amount": "5.00",
    "currency": "AZN",
    "description": "Test description",
    "language": "en",
    "subMerchant": {
      "url": "http://test.com"
    },
    "ridByMerchant": "1234567890",
    "hppRedirectUrl": "http://test.com",
    "custAttrs": [
      {
        "rid": "template",
        "valAsStr": "golden_pay_lv"
      },
      {
        "rid": "F104",
        "valAsStr": "reference value"
      }
    ],
    "billingAddress": {
      "country": "AZE",
      "postCode": "1111",
      "regionCode": "10",
      "city": "Baku",
      "line1": "Ali mustafayev 5A"
    },
    "tdsPresetAreq": {
      "cardholderName": "Test Testov",
      "email": "test@test.az",
      "homePhone": {
        "subscriber": "120000000",
        "cc": "994"
      },
      "mobilePhone": {
        "subscriber": "700000000",
        "cc": "994"
      },
      "workPhone": {
        "subscriber": "120000000",
        "cc": "994"
      }
    }
  }
}
```

**Success response body**

```json
{
  "order": {
    "hppUrl": "https://test.millikart.az:8004",
    "id": 1944,
    "status": "Preparing",
    "password": "2gszuibs780x"
  }
}
```

| Field | Type | Description | Mandatory | Static |
| --- | --- | --- | --- | --- |
| `typeRid` | String | Order type | true | true |
| `amount` | String | Amount | true | false |
| `currency` | String | Currency short name | true | false |
| `language` | String | Order language | true | false |
| `description` | String | Order description | false | false |
| `subMerchant.url` | String | URL of the merchant's main page | true | true |
| `hppRedirectUrl` | String | Callback URL | true | true |
| `ridByMerchant` | String | Unique transaction ID on the merchant side (optional) | false | false |
| `custAttrs` | `List<Object>` | Custom attributes (optional). To see your reference number in our reports, add an object with `rid="F104"` and `valAsStr` set to your reference number | false | false |
| `billingAddress` | Object | Billing address | false | false |
| `billingAddress.country` | String | Country code (ISO 3166-1 alpha-3) | false | false |
| `billingAddress.postCode` | String | Postal code | false | false |
| `billingAddress.regionCode` | String | Region code | false | false |
| `billingAddress.city` | String | City | false | false |
| `billingAddress.line1` | String | Address line | false | false |
| `tdsPresetAreq` | String | Values required for 3-D Secure authentication | true | false |
| `tdsPresetAreq.cardholderName` | String | Cardholder name | true | false |
| `tdsPresetAreq.email` | String | Payer's email | true | false |
| `tdsPresetAreq.homePhone` | String | Payer's home phone | true | false |
| `tdsPresetAreq.mobilePhone` | String | Payer's mobile phone | true | false |
| `tdsPresetAreq.workPhone` | String | Payer's work phone | true | false |
| `subscriber` | String | Operator code and number | true | false |
| `cc` | String | Country calling code | true | false |
| `hppUrl` | String | Address of the card entry page | true | false |
| `id` | Integer | Order ID | true | false |
| `status` | String | Transaction status | true | false |
| `password` | String | Order password, needed to continue the transaction | true | false |

**URL sample**

```text
{{order.hppUrl}}/?id={{order.id}}&password={{order.password}}
```

### 5.2 Create order: NON-PSP payment with card saving

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `https://test.millikart.az:8083` | `/order` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

> At least one of `mobilePhone`, `homePhone` or `workPhone` must be provided, by either the client or the merchant.
> A phone sent in the request is shown on the payment page, and the client cannot edit it.
> If none is sent, the client has to enter one on the payment page to complete the payment.

**Request body**

```json
{
  "order": {
    "typeRid": "Order_SMS",
    "amount": "5.00",
    "currency": "AZN",
    "description": "Test description",
    "language": "en",
    "subMerchant": {
      "url": "http://test.com"
    },
    "ridByMerchant": "1234567890",
    "hppRedirectUrl": "http://test.com",
    "hppCofCapturePurposes": [
      "Cit"
    ],
    "custAttrs": [
      {
        "rid": "template",
        "valAsStr": "golden_pay_lv"
      },
      {
        "rid": "F104",
        "valAsStr": "reference value"
      }
    ],
    "billingAddress": {
      "country": "AZE",
      "postCode": "1111",
      "regionCode": "10",
      "city": "Baku",
      "line1": "Ali mustafayev 5A"
    },
    "tdsPresetAreq": {
      "cardholderName": "Test Testov",
      "email": "test@test.az",
      "homePhone": {
        "subscriber": "120000000",
        "cc": "994"
      },
      "mobilePhone": {
        "subscriber": "700000000",
        "cc": "994"
      },
      "workPhone": {
        "subscriber": "120000000",
        "cc": "994"
      }
    }
  }
}
```

**Success response body**

```json
{
  "order": {
    "hppUrl": "https://test.millikart.az:8004",
    "id": 1944,
    "status": "Preparing",
    "password": "2gszuibs780x"
  }
}
```

| Field | Type | Description | Mandatory | Static |
| --- | --- | --- | --- | --- |
| `typeRid` | String | Order type | true | true |
| `amount` | String | Amount | true | false |
| `currency` | String | Currency short name | true | false |
| `language` | String | Order language | true | false |
| `hppCofCapturePurposes` | `List<String>` | Purposes for which the card is stored (card on file) | true | true |
| `description` | String | Order description | false | false |
| `subMerchant.url` | String | URL of the merchant's main page | true | true |
| `hppRedirectUrl` | String | Callback URL | true | true |
| `ridByMerchant` | String | Unique transaction ID on the merchant side (optional) | false | false |
| `custAttrs` | `List<Object>` | Custom attributes (optional). To see your reference number in our reports, add an object with `rid="F104"` and `valAsStr` set to your reference number | false | false |
| `billingAddress` | Object | Billing address | false | false |
| `billingAddress.country` | String | Country code (ISO 3166-1 alpha-3) | false | false |
| `billingAddress.postCode` | String | Postal code | false | false |
| `billingAddress.regionCode` | String | Region code | false | false |
| `billingAddress.city` | String | City | false | false |
| `billingAddress.line1` | String | Address line | false | false |
| `tdsPresetAreq` | String | Values required for 3-D Secure authentication | true | false |
| `tdsPresetAreq.cardholderName` | String | Cardholder name | true | false |
| `tdsPresetAreq.email` | String | Payer's email | true | false |
| `tdsPresetAreq.homePhone` | String | Payer's home phone | true | false |
| `tdsPresetAreq.mobilePhone` | String | Payer's mobile phone | true | false |
| `tdsPresetAreq.workPhone` | String | Payer's work phone | true | false |
| `subscriber` | String | Operator code and number | true | false |
| `cc` | String | Country calling code | true | false |
| `hppUrl` | String | Address of the card entry page | true | false |
| `id` | Integer | Order ID | true | false |
| `status` | String | Transaction status | true | false |
| `password` | String | Order password, needed to continue the transaction | true | false |

**URL sample**

```text
{{order.hppUrl}}/?id={{order.id}}&password={{order.password}}
```

### 5.3 Create order: recurring payment

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `http://test.millikart.az:8000` | `/order` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

**Request body**

```json
{
  "order": {
    "typeRid": "Order_recurrent",
    "amount": "5.00",
    "currency": "AZN",
    "description": "Test description",
    "ridByMerchant": "123456",
    "language": "en",
    "hppCofCapturePurposes": [
      "Cit"
    ],
    "custAttrs": [
      {
        "rid": "F104",
        "valAsStr": "reference value"
      }
    ]
  }
}
```

**Response body**

```json
{
  "order": {
    "hppUrl": "https://test.millikart.az:8004",
    "id": 1944,
    "status": "Preparing",
    "password": "2gszuibs780x"
  }
}
```

| Field | Type | Description |
| --- | --- | --- |
| `typeRid` | String | Order type |
| `amount` | String | Amount |
| `currency` | String | Currency short name |
| `language` | String | Order language |
| `description` | String | Order description |
| `ridByMerchant` | String | Transaction ID on the merchant side |
| `hppUrl` | String | Address of the card entry page |
| `id` | Integer | Order ID |
| `status` | String | Transaction status |
| `password` | String | Order password, needed to continue the transaction |
| `custAttrs` | `List<Object>` | Custom attributes (optional). To see your reference number in our reports, add an object with `rid="F104"` and `valAsStr` set to your reference number |

### 5.4 Set source token

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `http://test.millikart.az:8000` | `/order/{order.id}/set-src-token?password={order.password}` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

**Request body**

```json
{
  "token": {
    "storedId": 9217
  }
}
```

**Response body**

```json
{
  "order": {
    "status": "Preparing",
    "cvv2AuthStatus": "IneligibleOrder",
    "tdsV1AuthStatus": "IneligibleOrder",
    "tdsV2AuthStatus": "IneligibleOrder",
    "otpAutStatus": "NotSupportedIss",
    "srcToken": {
      "id": 3410,
      "paymentMethod": "Card",
      "role": "Src",
      "status": "Active",
      "regTime": "2022-09-21 18:01:44",
      "displayName": "401200******3337",
      "card": {
        "expiration": "0323",
        "brand": "Mastercard"
      }
    }
  }
}
```

| Field | Type | Description |
| --- | --- | --- |
| `token.storedId` | Integer | Token value |
| `order.status` | String | Order status |
| `order.cvv2AuthStatus` | String | CVV2 authentication status |
| `order.tdsV1AuthStatus` | String | 3-D Secure v1 authentication status |
| `order.tdsV2AuthStatus` | String | 3-D Secure v2 authentication status |
| `order.otpAutStatus` | String | OTP authentication status |
| `order.srcToken` | Object | Source token details |
| `order.tdsData.aReq` | Object | Required AReq data from the ACS |

### 5.5 Execute transaction

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `http://test.millikart.az:8000` | `/order/{order.id}/exec-tran` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

**Request body**

```json
{
  "tran": {
    "phase": "Single",
    "amount": "5.00"
  }
}
```

**Response body**

```json
{
  "tran": {
    "approvalCode": "704731",
    "match": {
      "tranActionId": "220921-14111479-000x1d=",
      "ridByPmo": "220921512320958690"
    }
  }
}
```

| Field | Type | Description |
| --- | --- | --- |
| `phase` | String | `Single` (static) |
| `conditions.cofCapturePurposes` | `List<String>` | `"Cit"` (static value) |
| `match.tranActionId` | String | Transaction ID in the e-commerce module |
| `match.ridByPmo` | String | Transaction ID in the core system |

### 5.6 Reversal

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `http://test.millikart.az:8000` | `/order/{order.id}/exec-tran` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

**Request body**

```json
{
  "tran": {
    "voidKind": "Full",
    "amount": "5.00",
    "phase": "Single"
  }
}
```

**Response body**

```json
{
  "tran": {
    "approvalCode": "340775",
    "match": {
      "tranActionId": "220613-09172925-000hbr=",
      "ridByPmo": "220613334596244733"
    }
  }
}
```

> For a partial reversal send `"voidKind": "Partial"`.

### 5.7 Refund

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `http://test.millikart.az:8000` | `/order/{order.id}/exec-tran` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

**Request body**

```json
{
  "tran": {
    "phase": "Single",
    "amount": "1.00",
    "type": "Refund"
  }
}
```

**Response body**

```json
{
  "tran": {
    "approvalCode": "340775",
    "match": {
      "tranActionId": "220613-09172925-000hbr=",
      "ridByPmo": "220613334596244733"
    }
  }
}
```

### 5.8 Transaction details

| Method | Test URL | URI |
| --- | --- | --- |
| `GET` | `http://test.millikart.az:8000` | `/order/{order.id}?password={order.password}` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

#### 5.8.1 Additional GET parameters

| Parameter | Value |
| --- | --- |
| `orderDetailLevel` | 2 |
| `tokenDetailLevel` | 2 |
| `tranDetailLevel` | 2 |

#### 5.8.2 Success response without GET parameters

**Example request**

```text
http://{{baseUrl}}/order/{{orderId}}?password={{password}}
```

**Response body**

```json
{
  "order": {
    "id": 7117,
    "typeRid": "Order_SMS",
    "ridByMerchant": "123123871283618376123",
    "prevStatus": "Preparing",
    "status": "FullyPaid",
    "lastStatusLogin": "Admin",
    "amount": 5,
    "currency": "AZN",
    "createTime": "2022-12-05 11:05:34",
    "finishTime": "2022-12-06 11:06:25",
    "type": {
      "allowVoid": false,
      "title": "Order SMS"
    }
  }
}
```

#### 5.8.3 Success response with `orderDetailLevel=2`

**Example request**

```text
http://{{baseUrl}}/order/{{orderId}}?password={{password}}&orderDetailLevel=2
```

**Response body**

```json
{
  "order": {
    "id": 11338,
    "hppUrl": "https://test.millikart.az:8004",
    "password": "1h1pq153fk8xk",
    "status": "FullyPaid",
    "ridByMerchant": "123123871283618376123",
    "prevStatus": "Preparing",
    "lastStatusLogin": "Admin",
    "amount": 5,
    "currency": "AZN",
    "terminal": {
      "id": 1,
      "rid": "asd",
      "title": "Term",
      "mcc": 743,
      "status": "Active"
    },
    "srcAmount": 5,
    "srcAmountFull": 5,
    "srcCurrency": "AZN",
    "dstAmount": 5,
    "dstCurrency": "AZN",
    "createTime": "2023-03-14 10:31:23",
    "lastTran": {
      "approvalCode": "629677",
      "actionId": "230314-06303941-0024iz=",
      "orderId": 11338,
      "terminalId": 1,
      "rrn": "629677123123123123",
      "merchantId": 1,
      "billingStatus": "Normal",
      "isReversal": false,
      "ridByAcquirer": "230314000000002720",
      "ridByPmo": "230314000000002720",
      "regTime": "2023-03-14 10:30:39",
      "clearDay": "2020-06-18",
      "clearAmount": 5,
      "clearCcy": "AZN",
      "amount": 5,
      "currency": "AZN",
      "description": "Purchase",
      "phase": "Single",
      "type": "Purchase"
    },
    "storedTokens": [
      {
        "id": 9217
      }
    ],
    "cvv2AuthStatus": "Provided",
    "tdsV1AuthStatus": "IneligibleOrder",
    "tdsV2AuthStatus": "NotSupportedIss",
    "authorizedChargeAmount": 5,
    "clearedChargeAmount": 5,
    "clearedRefundAmount": 0,
    "description": " test order",
    "language": "en",
    "merchant": {
      "id": 1,
      "title": "Merch",
      "businessAddress": {
        "country": "RUS",
        "countryA2": "RU",
        "countryN3": 643,
        "postCode": "Postal Code",
        "regionCode": "AZ",
        "city": "BAKU",
        "streetAddress": "KARLMARKS",
        "line1": "LINE",
        "line2": "LINE2",
        "line3": "LINE3"
      }
    },
    "initiationEnvKind": "Browser",
    "type": {
      "allowVoid": true,
      "hppTranPhase": "Single",
      "secretLength": 6,
      "title": "Order_SMS",
      "rid": "Order_SMS",
      "paymentMethods": [
        "Card"
      ],
      "allowTdsAttempt": false,
      "allowTdsCant": false,
      "allowTdsChallenged": true,
      "allowTranTypes": [
        "Purchase",
        "Refund",
        "CheckToken"
      ],
      "allowTranPhases": [
        "Prepare",
        "Auth",
        "Clearing",
        "Single"
      ],
      "allowAuthKinds": [
        "Final"
      ],
      "allowCofStoreUsages": [
        "Cit",
        "PartialShipment",
        "Instalment",
        "Recurring",
        "UnspecifiedMit",
        "DelayedCharge"
      ],
      "orderClass": "Sale",
      "allowCVV2": true
    },
    "hppCofCapturePurposes": [
      "Cit"
    ],
    "custAttrs": [
      {
        "rid": "PrevStatus",
        "valAsStr": "Preparing"
      },
      {
        "rid": "PmoResultCode",
        "valAsStr": "Approved"
      },
      {
        "rid": "DeclineDescription",
        "valAsStr": "Invalid PAN"
      },
      {
        "rid": "PmoDeclineDescription",
        "valAsStr": "Invalid cvv2 for this card."
      }
    ],
    "reportPubs": {}
  }
}
```

The `DeclineDescription` and `PmoDeclineDescription` objects exist only if the transaction ended with an error.

#### 5.8.4 Success response with `tokenDetailLevel=2`

**Example request**

```text
http://{{baseUrl}}/order/{{orderId}}?password={{password}}&tokenDetailLevel=2
```

**Response body**

```json
{
  "order": {
    "id": 11338,
    "typeRid": "Order_SMS",
    "status": "FullyPaid",
    "ridByMerchant": "123123871283618376123",
    "prevStatus": "Preparing",
    "lastStatusLogin": "Admin",
    "amount": 5,
    "currency": "AZN",
    "createTime": "2023-03-14 10:31:23",
    "srcToken": {
      "id": 9216,
      "paymentMethod": "Card",
      "role": "Src",
      "status": "Active",
      "regTime": "2023-03-14 10:31:30",
      "entryMode": "ECommerce",
      "displayName": "426863******3689",
      "owner": {},
      "card": {
        "authentication": {
          "needCvv2": false,
          "needTds": false,
          "tranId": "b69dbf41-eed1-4408-a6e2-2575e9ba849b",
          "tdsDsTranId": "417f70c3-f337-4207-9f06-8a892175a4f8",
          "timestamp": "2022-12-06 11:58:20",
          "tdsProtocolVer": "2.1.0",
          "tdsARes": "{\"threeDSServerTransID\":\"b69dbf41-eed1-4408-a6e2-2575e9ba849b\",\"acsTransID\":\"df2d4b9c-ea43-4f51-afc9-75aedcdd4bf1\",\"dsTransID\":\"417f70c3-f337-4207-9f06-8a892175a4f8\",\"messageType\":\"ARes\",\"messageVersion\":\"2.1.0\",\"messageExtension\":[{\"name\":\"MesExt1\",\"id\":\"ID1\",\"criticalityIndicator\":false,\"data\":{\"valueOne\":\"value\"}}],\"dsReferenceNumber\":\"3DS_LOA_DIS_PPFU_020100_00010\",\"acsReferenceNumber\":\"3DS_LOA_ACS_PPFU_020100_00013\",\"acsChallengeMandated\":\"N\",\"acsOperatorID\":\"acsOperatorUL\",\"acsURL\":\"https://test.millikart.az:9607/\",\"authenticationType\":\"02\",\"transStatus\":\"C\"}"
        },
        "expiration": "0131",
        "brand": "Visa",
        "issuerRid": "4268",
        "restoredFromId": 9217
      }
    },
    "type": {
      "allowVoid": false,
      "title": "Order_SMS",
      "allowCVV2": false
    }
  }
}
```

#### 5.8.5 Success response with `tranDetailLevel=2`

**Example request**

```text
http://{{baseUrl}}/order/{{orderId}}?password={{password}}&tranDetailLevel=2
```

**Response body**

```json
{
  "order": {
    "id": 11338,
    "typeRid": "Order_SMS",
    "status": "FullyPaid",
    "ridByMerchant": "123123871283618376123",
    "lastStatusLogin": "Admin",
    "prevStatus": "Preparing",
    "amount": 5,
    "currency": "AZN",
    "createTime": "2023-03-14 10:31:23",
    "trans": [
      {
        "approvalCode": "629677",
        "actionId": "230314-06303941-0024iz=",
        "orderId": 11338,
        "terminalId": 1,
        "merchantId": 1,
        "billingStatus": "Normal",
        "isReversal": false,
        "ridByAcquirer": "230314000000002720",
        "ridByPmo": "230314000000002720",
        "regTime": "2023-03-14 10:30:39",
        "clearDay": "2020-06-18",
        "clearAmount": 5,
        "clearCcy": "AZN",
        "amount": 5,
        "rrn": "629677123123123123",
        "currency": "AZN",
        "description": "Purchase",
        "phase": "Single",
        "type": "Purchase"
      }
    ],
    "type": {
      "allowVoid": false,
      "title": "Order_SMS",
      "allowCVV2": false
    }
  }
}
```

#### 5.8.6 Success response with all three parameters

**Example request**

```text
http://{{baseUrl}}/order/{{orderId}}?password={{password}}&orderDetailLevel=2&tokenDetailLevel=2&tranDetailLevel=2
```

**Response body**

```json
{
  "order": {
    "id": 11338,
    "hppUrl": "https://test.millikart.az:8004",
    "password": "1h1pq153fk8xk",
    "status": "FullyPaid",
    "ridByMerchant": "123123871283618376123",
    "prevStatus": "Preparing",
    "lastStatusLogin": "Admin",
    "amount": 5,
    "currency": "AZN",
    "terminal": {
      "id": 1,
      "rid": "asd",
      "title": "Term",
      "mcc": 743,
      "status": "Active"
    },
    "srcAmount": 5,
    "srcAmountFull": 5,
    "srcCurrency": "AZN",
    "dstAmount": 5,
    "dstCurrency": "AZN",
    "createTime": "2023-03-14 10:31:23",
    "storedTokens": [
      {
        "id": 9217
      }
    ],
    "trans": [
      {
        "approvalCode": "629677",
        "actionId": "230314-06303941-0024iz=",
        "orderId": 11338,
        "terminalId": 1,
        "merchantId": 1,
        "billingStatus": "Normal",
        "isReversal": false,
        "ridByAcquirer": "230314000000002720",
        "ridByPmo": "230314000000002720",
        "regTime": "2023-03-14 10:30:39",
        "clearDay": "2020-06-18",
        "clearAmount": 5,
        "clearCcy": "AZN",
        "amount": 5,
        "rrn": "629677123123123123",
        "currency": "AZN",
        "description": "Purchase",
        "phase": "Single",
        "type": "Purchase"
      }
    ],
    "cvv2AuthStatus": "Provided",
    "tdsV1AuthStatus": "IneligibleOrder",
    "tdsV2AuthStatus": "NotSupportedIss",
    "authorizedChargeAmount": 5,
    "clearedChargeAmount": 5,
    "clearedRefundAmount": 0,
    "description": " test order",
    "language": "en",
    "srcToken": {
      "id": 9216,
      "paymentMethod": "Card",
      "role": "Src",
      "status": "Active",
      "regTime": "2023-03-14 10:31:30",
      "entryMode": "ECommerce",
      "displayName": "426863******3689",
      "owner": {},
      "card": {
        "authentication": {
          "needCvv2": false,
          "needTds": false
        },
        "expiration": "0131",
        "brand": "Visa",
        "restoredFromId": 9217,
        "issuerRid": "4268"
      }
    },
    "merchant": {
      "id": 1,
      "title": "Merch",
      "businessAddress": {
        "country": "RUS",
        "countryA2": "RU",
        "countryN3": 643,
        "postCode": "Postal Code",
        "regionCode": "AZ",
        "city": "BAKU",
        "streetAddress": "KARLMARKS",
        "line1": "LINE",
        "line2": "LINE2",
        "line3": "LINE3"
      }
    },
    "initiationEnvKind": "Browser",
    "type": {
      "allowVoid": true,
      "hppTranPhase": "Single",
      "secretLength": 6,
      "title": "Order_SMS",
      "rid": "Order_SMS",
      "paymentMethods": [
        "Card"
      ],
      "allowTdsAttempt": false,
      "allowTdsCant": false,
      "allowTdsChallenged": true,
      "allowTranTypes": [
        "Purchase",
        "Refund",
        "CheckToken"
      ],
      "allowTranPhases": [
        "Prepare",
        "Auth",
        "Clearing",
        "Single"
      ],
      "allowAuthKinds": [
        "Final"
      ],
      "allowCofStoreUsages": [
        "Cit",
        "PartialShipment",
        "Instalment",
        "Recurring",
        "UnspecifiedMit",
        "DelayedCharge"
      ],
      "orderClass": "Sale",
      "allowCVV2": true
    },
    "hppCofCapturePurposes": [
      "Cit"
    ],
    "custAttrs": [
      {
        "rid": "PrevStatus",
        "valAsStr": "Preparing"
      },
      {
        "rid": "PmoResultCode",
        "valAsStr": "Approved"
      },
      {
        "rid": "DeclineDescription",
        "valAsStr": "Invalid PAN"
      },
      {
        "rid": "PmoDeclineDescription",
        "valAsStr": "Invalid cvv2 for this card."
      }
    ],
    "reportPubs": {}
  }
}
```

The `DeclineDescription` and `PmoDeclineDescription` objects exist only if the transaction ended with an error.

#### 5.8.7 Main response fields

| Field | Type | Description |
| --- | --- | --- |
| `order.status` | String | Current status of the transaction |
| `order.trans` | `List<Object>` | Additional information about each transaction of this purchase (purchase, reversals, refunds) |
| `order.srcToken` | Object | Information about the source card |
| `order.srcToken.card.restoredFromId` | Integer | Card token ID. **Present only for a transaction with an already saved card.** |
| `custAttrs.rid = "PrevStatus"` | String | Previous status of the transaction |
| `custAttrs.rid = "DeclineDescription"` | String | Decline description on the e-commerce module side (may be absent) |
| `custAttrs.rid = "PmoDeclineDescription"` | String | Decline description on the PC core system side (may be absent) |
| `custAttrs.rid = "PmoResultCode"` | String | Decline code on the PC core system side (may be absent) |
| `storedTokens.id` | `List<Object>` | ID of the saved card token. **Present only for a card save transaction.** |

> To find the error description of a transaction:
>
> 1. Look for `custAttrs.rid = "DeclineDescription"`.
>
>     If the object exists, its `valAsStr` field holds the decline description. If it does not, go to step 2.
>
> 2. Look for `custAttrs.rid = "PmoResultCode"`.
>
>     You can also check `custAttrs.rid = "PmoDeclineDescription"`: it holds additional information about the failed transaction.

#### 5.8.8 Main status values

| Value | Description |
| --- | --- |
| `FullyPaid` | Successful purchase transaction |
| `Rejected` | Failed transaction |
| `Expired` | Transaction timed out |
| `Closed` | Transaction closed: no further API requests can be sent for it |
| `PartPaid` | Transaction partially reversed or partially refunded |
| `Cancelled` | Fully reversed |
| `Refused` | Fully refunded |

> **To check a completed purchase:** make sure that the `order.trans` array is not empty or null, that `trans.billingStatus` is `"Normal"` and that `trans.ridByPmo` (the unique transaction ID in the MilliKart Processing Center) is not null. If all three conditions are met, the transaction is successful.
>
> **If a successful transaction was reversed or refunded,** the `order.trans` array holds several objects: the purchase, the reversal and the refund. Check `trans.description` of each:
>
> 1. `order.trans.description = "Purchase"` — the object describes the purchase.
> 2. `order.trans.description = "Purchase - Void"` — the object describes a reversal. The reversal is successful if `order.trans.billingStatus = "Normal"` and `order.trans.ridByPmo` is not null.
> 3. `order.trans.description = "Refund"` — the object describes a refund. The refund is successful if `order.trans.billingStatus = "Normal"` and `order.trans.ridByPmo` is not null.
>
> To find the most recent transaction, compare `order.trans.regTime` of the objects.
>
> `order.trans.clearAmount` is the amount of the operation: positive (for example, 1.0) for a purchase, negative (for example, -1.0) for a reversal or a refund.

### 5.9 Create order: card to card (P2P)

| Method | Test URL | URI |
| --- | --- | --- |
| `POST` | `https://test.millikart.az:8083` | `/order` |

| Header | Value |
| --- | --- |
| `Content-Type` | `application/json` |
| `Authorization` | `Basic <value>` |

> At least one of `mobilePhone`, `homePhone` or `workPhone` must be provided, by either the client or the merchant.
> A phone sent in the request is shown on the payment page, and the client cannot edit it.
> If none is sent, the client has to enter one on the payment page to complete the payment.

**Request body**

```json
{
  "order": {
    "typeRid": "Order_P2P_1",
    "amount": "5.00",
    "currency": "AZN",
    "description": "Test description",
    "language": "en",
    "subMerchant": {
      "url": "http://test.com"
    },
    "ridByMerchant": "1234567890",
    "hppRedirectUrl": "http://test.com",
    "remittanceMessage": "some remittance message",
    "custAttrs": [
      {
        "rid": "template",
        "valAsStr": "golden_pay_lv"
      },
      {
        "rid": "F104",
        "valAsStr": "reference value"
      }
    ],
    "billingAddress": {
      "country": "AZE",
      "postCode": "1111",
      "regionCode": "10",
      "city": "Baku",
      "line1": "Ali mustafayev 5A"
    },
    "tdsPresetAreq": {
      "cardholderName": "Test Testov",
      "email": "test@test.az",
      "homePhone": {
        "subscriber": "120000000",
        "cc": "994"
      },
      "mobilePhone": {
        "subscriber": "700000000",
        "cc": "994"
      },
      "workPhone": {
        "subscriber": "120000000",
        "cc": "994"
      }
    }
  }
}
```

**Success response body**

```json
{
  "order": {
    "id": 10180,
    "hppUrl": "https://test.millikart.az:8004",
    "password": "1ro7d35nyw1ax",
    "status": "Preparing",
    "cvv2AuthStatus": "Required",
    "secret": "451835"
  }
}
```

| Field | Type | Description | Mandatory | Static |
| --- | --- | --- | --- | --- |
| `typeRid` | String | Order type | true | true |
| `amount` | String | Amount | true | false |
| `currency` | String | Currency short name | true | false |
| `language` | String | Order language | true | false |
| `description` | String | Order description | false | false |
| `subMerchant.url` | String | URL of the merchant's main page | true | true |
| `hppRedirectUrl` | String | Callback URL | true | true |
| `ridByMerchant` | String | Unique transaction ID on the merchant side (optional) | false | false |
| `remittanceMessage` | String | Remittance message | true | false |
| `custAttrs` | `List<Object>` | Custom attributes (optional). To see your reference number in our reports, add an object with `rid="F104"` and `valAsStr` set to your reference number | false | false |
| `billingAddress` | Object | Billing address | false | false |
| `billingAddress.country` | String | Country code (ISO 3166-1 alpha-3) | false | false |
| `billingAddress.postCode` | String | Postal code | false | false |
| `billingAddress.regionCode` | String | Region code | false | false |
| `billingAddress.city` | String | City | false | false |
| `billingAddress.line1` | String | Address line | false | false |
| `tdsPresetAreq` | String | Values required for 3-D Secure authentication | true | false |
| `tdsPresetAreq.cardholderName` | String | Cardholder name | true | false |
| `tdsPresetAreq.email` | String | Payer's email | true | false |
| `tdsPresetAreq.homePhone` | String | Payer's home phone | true | false |
| `tdsPresetAreq.mobilePhone` | String | Payer's mobile phone | true | false |
| `tdsPresetAreq.workPhone` | String | Payer's work phone | true | false |
| `subscriber` | String | Operator code and number | true | false |
| `cc` | String | Country calling code | true | false |
| `hppUrl` | String | Address of the card entry page | true | false |
| `id` | Integer | Order ID | true | false |
| `status` | String | Transaction status | true | false |
| `password` | String | Order password, needed to continue the transaction | true | false |

**URL sample**

```text
{{order.hppUrl}}/?id={{order.id}}&password={{order.password}}
```
