# @flipcash/sdk

Node SDK for Flipcash bots: chat events, private groups, and payments that a policy checks before
anything is signed. Built from `:services:sdk-js` in code-android-app; not published.

Needs Node 20.19 or 22.12 and later: the package is CommonJS and requires `@noble/ed25519`, an ES
module, which older Node can't `require()`.

```ts
import { connect, keyFromEnv, usd } from "@flipcash/sdk";

const bot = await connect({
  botName: "ArcadeBot",                    // user agent: Flipcash/Bot/ArcadeBot
  key: keyFromEnv("FLIPCASH_ACCESS_KEY"),  // 12 or 24 words; prints as [redacted]
  policy: { maxPerPayment: usd("5.00"), maxPerDay: usd("50.00") },
});
```

## Events

`bot.on(name, handler)` with `message`, `reaction`, `boost`, `payment`, `refused` or `error`.
A `boost` is reported only when the actor's earlier total on that message and emoji is known: on a
message the bot posted, or one it saw arrive. After a reconnect, totals for the bot's own messages
are reloaded; others are skipped until known again. An `error` with `fatal: true` means the bot
stopped, for example because the server refused the key.

## Payments

`bot.send({ chat, to, amount, trigger, idempotencyKey })` and `bot.sendMany([...])` pay in USDF.
Each payment needs a trigger from `bot.triggers.register(name).from(source)` and an idempotency
key. `source` is `{ id }` or an SDK event; a trigger made from an event pays only in that event's
chat; a repeated key returns the first result and never pays again. `sendMany` pays members of one
chat in one intent, so the batch lands or fails as a whole, and policy checks the whole batch first.

Policy refuses, and emits `refused` with the reason, when any of these holds:

| reason              | when                                                           |
| ------------------- | -------------------------------------------------------------- |
| `dry-run`           | `policy.dryRun` is not `false` (the default is `true`)         |
| `no-trigger`        | the trigger didn't come from this bot's `bot.triggers`         |
| `payee-not-in-chat` | the payee isn't a member of `chat`, or `chat` isn't the trigger's chat |
| `over-payment-cap`  | the amount is over `policy.maxPerPayment` (default $10.00)     |
| `over-daily-cap`    | the rolling 24 hours would pass `policy.maxPerDay` (default $100.00, at most $1,000.00) |

The daily total lives in the process: a restart starts it at zero.

`dryRun` stops payments only. `bot.chats.create` and `chat.post` always reach the server.

## Errors

A call given bad arguments throws an `Error` before it returns; a call that fails on
the network rejects its promise. Inside an `async` function, `await` turns both into a rejection.
