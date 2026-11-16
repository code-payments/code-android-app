// The arcade flow from the SDK plan, in dry run. CI typechecks this file against the packed tarball
// and never runs it: running it logs in, creates a private group and posts to it, because dryRun
// stops payments only. Payments here are checked by policy and reported as "refused: dry-run".
import { connect, usd, keyFromEnv, type BoostEvent } from "@flipcash/sdk";

const bot = await connect({
  botName: "ArcadeBot",                      // sent as the user agent "Flipcash/Bot/ArcadeBot"
  key: keyFromEnv("FLIPCASH_ACCESS_KEY"),    // prints, stringifies and serialises as [redacted]
  policy: {
    dryRun: true,                            // the default; set false to submit payments
    maxPerPayment: usd("25.00"),
    maxPerDay: usd("200.00"),                // rolling 24 hours; at most $1,000.00
    payees: "chat-members",                  // members of the payment's chat only
  },
});

// Only a trigger the bot registered can lead to a payment.
const gameResult = bot.triggers.register("game-result");

const lobby = await bot.chats.create({ name: "Flip Arcade", private: true });
const round = await lobby.post("Round 42: boost this message with 🎮 $1 to enter");
const entrants = new Set<string>();

bot.on("boost", (e: BoostEvent) => {
  if (e.messageId !== round.id || e.emoji !== "🎮") return;
  if (!e.amount.equals(usd("1.00"))) return;
  entrants.add(e.from.userId);
});

export async function payWinner(roundId: string, winnerId: string) {
  if (!entrants.has(winnerId)) throw new Error("winner did not enter");

  const pot = usd("1.00").times(entrants.size);
  const result = await bot.send({
    chat: lobby.id,
    to: winnerId,
    amount: pot,
    trigger: gameResult.from({ id: roundId }),
    idempotencyKey: `round-${roundId}-payout`,
  });
  if (result.status === "sent") await lobby.post(`🏆 Paid ${pot} to the winner`);
}

bot.on("refused", (r) => {
  // reason: "dry-run" | "over-payment-cap" | "over-daily-cap" | "payee-not-in-chat" | "no-trigger"
  console.warn(`refused ${r.idempotencyKey}: ${r.reason}`);
});

bot.on("error", (e) => {
  console.error(e.message);
  if (e.fatal) process.exitCode = 1;
});
