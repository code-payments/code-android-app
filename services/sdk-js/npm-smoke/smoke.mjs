// Smoke test of the packed @flipcash/sdk, run by run.sh from a clean install. It loads the package
// both ways, checks the public exports, the pure helpers, key redaction, argument checks and the
// libsodium load shim in index.js. Every
// connect() call in those checks has a bad argument and must reject before it connects.
// The facade's network behaviour is tested in Kotlin (services/sdk-js jsTest) behind fake servers.
//
// The last step is a live read, skipped unless OCP_LIVE=1 and FLIPCASH_TEST_ACCESS_KEY_FILE names a
// file holding a test account's access key words. It connects (Login, then the event stream, whose
// pings the SDK answers), counts events for a few seconds and closes. It registers no handler that
// posts or pays, and prints counts only: never the key, ids or content.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { inspect } from "node:util";
import * as sdk from "@flipcash/sdk";
import { connect, keyFromEnv, keyFromFile, usd } from "@flipcash/sdk";

const require = createRequire(import.meta.url);
// The package's own libsodium-sumo, read before anything awaits. Its WASM loads asynchronously, so
// this is the value the Kotlin bindings captured as they loaded: the package's index.js forwarder.
const sumo = createRequire(require.resolve("@flipcash/sdk"))("libsodium-sumo");
const sodiumInitAtLoad = sumo._sodium_init;

let passed = 0;
async function check(name, body) {
  await body();
  passed++;
  console.log(`ok ${passed} ${name}`);
}

// The BIP39 test vector: a valid 12 word phrase that guards no funds.
const WORDS = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

function assertNoWords(name, value) {
  const views = [
    String(value),
    inspect(value, { depth: null, showHidden: true, getters: true }),
    (() => { try { return JSON.stringify(value) ?? ""; } catch { return ""; } })(),
  ];
  if (value instanceof Error) views.push(value.message, String(value.stack));
  for (const view of views) {
    assert.ok(!view.includes("abandon"), `${name} shows the access key: ${view.slice(0, 200)}`);
  }
}

/** connect() must throw before it returns; a returned promise would start a real login. */
function connectRejects(name, options, message) {
  let returned;
  try {
    returned = connect(options);
  } catch (e) {
    assert.match(e.message, message, name);
    assertNoWords(name, e);
    return;
  }
  // Stop before the promise's first step (loading libsodium) lets it reach the network.
  console.error(`not ok: connect() accepted ${name} and returned ${typeof returned}`);
  process.exit(1);
}

await check("the CommonJS and ES module entries are the same objects", () => {
  const cjs = require("@flipcash/sdk");
  assert.equal(cjs.connect, connect);
  assert.equal(cjs.usd, usd);
});

// Node adds these to the ES module view of any CommonJS package (`module.exports` from Node 23).
const INTEROP_KEYS = new Set(["default", "module.exports"]);

await check("the package exports exactly the SDK's API", () => {
  assert.deepEqual(
    Object.keys(sdk).filter((k) => !INTEROP_KEYS.has(k)).sort(),
    [
      "BoostEvent", "Bot", "Chat", "Chats", "ErrorEvent", "MessageEvent", "PaymentEvent", "PaymentPart",
      "PostedMessage", "ReactionEvent", "RefusedEvent", "SecretKey", "SendResult", "Trigger", "TriggerRef",
      "Triggers", "Usd", "User", "connect", "keyFromEnv", "keyFromFile", "usd",
    ],
  );
  for (const [name, value] of Object.entries(sdk)) {
    if (!INTEROP_KEYS.has(name)) assert.equal(typeof value, "function", `${name} is not loaded`);
  }
});

await check("usd parses, prints and compares in whole cents", () => {
  assert.equal(`${usd("1.00")}`, "$1.00");
  assert.equal(`${usd("2.5")}`, "$2.50");
  assert.equal(`${usd(3)}`, "$3.00");
  assert.equal(JSON.stringify({ pot: usd("0.10") }), '{"pot":"0.10"}');
  assert.ok(usd("1.00").times(3).equals(usd("3.00")));
  assert.ok(usd("0.10").plus(usd("0.20")).equals(usd("0.30")));
  assert.ok(!usd("1.00").equals(usd("1.01")));
  assert.ok(usd("1.00") instanceof sdk.Usd);
  assert.ok(usd("1.00").compareTo(usd("2.00")) < 0);
});

await check("usd refuses amounts it can't hold exactly", () => {
  for (const bad of ["1.001", "-1", "abc", "", "1e3", NaN, Infinity, -0.5, 0.001, null, undefined, {}]) {
    assert.throws(() => usd(bad), Error, `usd(${String(bad)})`);
  }
  assert.throws(() => usd("1.00").times(1.5), /whole number/);
});

await check("a key from the environment never shows its words", () => {
  process.env.SMOKE_FLIPCASH_KEY = WORDS;
  const key = keyFromEnv("SMOKE_FLIPCASH_KEY");
  delete process.env.SMOKE_FLIPCASH_KEY;
  assert.ok(key instanceof sdk.SecretKey);
  assert.equal(String(key), "SecretKey([redacted])");
  assert.equal(JSON.stringify({ key }), '{"key":"[redacted]"}');
  assertNoWords("the key", key);
  assertNoWords("an object holding the key", { nested: [key] });
});

await check("bad keys are refused without echoing what was read", () => {
  assert.throws(() => keyFromEnv("SMOKE_FLIPCASH_KEY_UNSET"), /is not set/);
  process.env.SMOKE_FLIPCASH_KEY = WORDS.replace("about", "abandon");
  try {
    keyFromEnv("SMOKE_FLIPCASH_KEY");
    assert.fail("an invalid phrase was accepted");
  } catch (e) {
    assert.match(e.message, /valid 12 or 24 word/);
    assertNoWords("the invalid-key error", e);
  } finally {
    delete process.env.SMOKE_FLIPCASH_KEY;
  }
  assert.throws(() => keyFromFile("/nonexistent/flipcash-key"), /could not read/);
});

await check("connect checks every argument before it connects", () => {
  process.env.SMOKE_FLIPCASH_KEY = WORDS;
  const key = keyFromEnv("SMOKE_FLIPCASH_KEY");
  delete process.env.SMOKE_FLIPCASH_KEY;
  connectRejects("no options", undefined, /takes \{ botName, key, policy \}/);
  connectRejects("no botName", { key }, /needs a botName/);
  connectRejects("a botName with a slash", { botName: "a/b", key }, /botName must be/);
  connectRejects("the raw words as the key", { botName: "b", key: WORDS }, /keyFromEnv\(\) or keyFromFile\(\)/);
  connectRejects("a key-shaped plain object", { botName: "b", key: { toString: () => "[redacted]" } }, /keyFromEnv/);
  connectRejects("an unknown option", { botName: "b", key, host: "localhost" }, /no option host/);
  connectRejects("an unknown policy field", { botName: "b", key, policy: { maxPerWeek: usd("1.00") } }, /unknown fields/);
  connectRejects("payees other than chat members", { botName: "b", key, policy: { payees: "anyone" } }, /payees/);
  connectRejects("a daily cap over the ceiling", { botName: "b", key, policy: { maxPerDay: usd("1000.01") } }, /maxPerDay/);
  connectRejects("a number as a cap", { botName: "b", key, policy: { maxPerPayment: 5 } }, /maxPerPayment/);
  connectRejects("a string as dryRun", { botName: "b", key, policy: { dryRun: "false" } }, /dryRun/);
});

// connect() starts libsodium as its first step, and only the live read below reaches it. Without the
// index.js forwarder the bindings hold undefined and connect() fails with "_sodium_init is not a
// function", so check what they hold works once libsodium has loaded.
await check("libsodium starts through what the bindings read as they loaded", async () => {
  assert.equal(typeof sodiumInitAtLoad, "function", "the bindings read _sodium_init before libsodium-sumo defined it");
  await sumo.ready;
  assert.ok([0, 1].includes(sodiumInitAtLoad()), "sodium_init failed");
});

console.log(`${passed} checks passed`);

const keyFile = process.env.FLIPCASH_TEST_ACCESS_KEY_FILE;
if (process.env.OCP_LIVE !== "1" || !keyFile) {
  console.log("live read skipped: needs OCP_LIVE=1 and FLIPCASH_TEST_ACCESS_KEY_FILE");
} else {
  const bot = await connect({ botName: "SdkSmoke", key: keyFromFile(keyFile) });
  const counts = { message: 0, reaction: 0, boost: 0, payment: 0, error: 0 };
  for (const name of Object.keys(counts)) bot.on(name, () => { counts[name]++; });
  await new Promise((resolve) => setTimeout(resolve, 5000));
  bot.close();
  assert.equal(counts.error, 0, "the event stream reported an error");
  console.log(`live read: connected and read the event stream for 5s (${JSON.stringify(counts)})`);
}
