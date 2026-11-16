// Typechecked, never run. Each @ts-expect-error line must fail to compile, so if index.d.ts fell
// back to `any` the directive itself would be the error and tsc would fail.
import {
  connect,
  keyFromEnv,
  usd,
  type Bot,
  type RefusalReason,
  type SendResult,
} from "@flipcash/sdk";

declare const bot: Bot;
const trigger = bot.triggers.register("game-result").from({ id: "round-1" });

bot.on("boost", (e) => {
  const total: string = `${e.total}`;
  const actor: string = e.from.userId;
  void total;
  void actor;
  // An event is a trigger source; the TriggerRef then pays only in e.chatId.
  const fromEvent = bot.triggers.register("boost-match").from(e);
  void fromEvent;
});
bot.on("refused", (r) => {
  const reason: RefusalReason = r.reason;
  void reason;
});
bot.on("error", (e) => {
  const fatal: boolean = e.fatal;
  void fatal;
});

// @ts-expect-error there is no "boosts" event
bot.on("boosts", () => {});

// @ts-expect-error a boost has no text
bot.on("boost", (e) => e.text);

// @ts-expect-error amounts are Usd values, not numbers
void bot.send({ chat: "c", to: "u", amount: 1, trigger, idempotencyKey: "k" });

// @ts-expect-error every payment needs an idempotency key
void bot.send({ chat: "c", to: "u", amount: usd("1.00"), trigger });

// @ts-expect-error the trigger must come from trigger.from(), not a plain object
void bot.send({ chat: "c", to: "u", amount: usd("1.00"), trigger: { name: "t", id: "x" }, idempotencyKey: "k" });

// @ts-expect-error the key is a SecretKey from keyFromEnv or keyFromFile, not the words
void connect({ botName: "b", key: "abandon abandon about" });

// @ts-expect-error connect needs a botName
void connect({ key: keyFromEnv("FLIPCASH_ACCESS_KEY") });

// @ts-expect-error policy has no such field
void connect({ botName: "b", key: keyFromEnv("K"), policy: { maxPerWeek: usd("1.00") } });

// @ts-expect-error payees is "chat-members" only
void connect({ botName: "b", key: keyFromEnv("K"), policy: { payees: "anyone" } });

// @ts-expect-error chats.create makes private groups only
void bot.chats.create({ name: "Lobby", private: false });

export async function statuses(): Promise<void> {
  const result: SendResult = await bot.send({
    chat: "c",
    to: "u",
    amount: usd("1.00"),
    trigger,
    idempotencyKey: "k",
  });
  // @ts-expect-error "ok" is not a status
  if (result.status === "ok") return;
  // @ts-expect-error a key-shaped object is not a SecretKey
  void connect({ botName: "b", key: { toString: () => "[redacted]" } });
  // @ts-expect-error an amount-shaped object is not a Usd
  void bot.send({ chat: "c", to: "u", amount: { equals: () => true }, trigger, idempotencyKey: "k" });
}
