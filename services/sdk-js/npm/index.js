'use strict';
// @flipcash/sdk: loads the Kotlin/JS facade in ./kotlin and re-exports its public API by name, so
// `import { connect } from "@flipcash/sdk"` works from both CommonJS and ES modules. Everything else
// the Kotlin build exports (other modules' test helpers) stays out of the package's API.

// The Kotlin libsodium bindings read `require('libsodium-sumo')._sodium_init` once, as they load.
// libsodium-sumo defines it only after its WASM has loaded, so without this the bindings keep
// `undefined` and connect() fails with "_sodium_init is not a function". The forwarder installed here
// is what they capture; by the time it's called, libsodium-sumo has replaced the property with the
// real function, and the forwarder calls that.
const sumo = require('libsodium-sumo');
if (typeof sumo._sodium_init !== 'function') {
  const forwarder = function sodiumInitForwarder() {
    const loaded = sumo._sodium_init;
    if (loaded === forwarder || typeof loaded !== 'function') {
      throw new Error('libsodium has not finished loading');
    }
    return loaded.apply(this, arguments);
  };
  sumo._sodium_init = forwarder;
}

const sdk = require('./kotlin/flipcash-sdk.js').com.flipcash.sdk;

exports.connect = sdk.connect;
exports.keyFromEnv = sdk.keyFromEnv;
exports.keyFromFile = sdk.keyFromFile;
exports.usd = sdk.usd;

// Classes, for instanceof checks. Their constructors are private: the SDK creates every instance.
exports.Bot = sdk.Bot;
exports.Chats = sdk.Chats;
exports.Chat = sdk.Chat;
exports.PostedMessage = sdk.PostedMessage;
exports.Triggers = sdk.Triggers;
exports.Trigger = sdk.Trigger;
exports.TriggerRef = sdk.TriggerRef;
exports.SecretKey = sdk.SecretKey;
exports.Usd = sdk.Usd;
exports.User = sdk.User;
exports.MessageEvent = sdk.MessageEvent;
exports.ReactionEvent = sdk.ReactionEvent;
exports.BoostEvent = sdk.BoostEvent;
exports.PaymentPart = sdk.PaymentPart;
exports.PaymentEvent = sdk.PaymentEvent;
exports.RefusedEvent = sdk.RefusedEvent;
exports.ErrorEvent = sdk.ErrorEvent;
exports.SendResult = sdk.SendResult;
