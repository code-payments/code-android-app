// Types for @flipcash/sdk. Hand-written over the Kotlin/JS output, which types every option and
// handler as `any`; the tarball smoke test typechecks the plan's arcade example against this file.

/** A US dollar amount in whole cents. `${amount}` gives "$1.00"; JSON gives "1.00". */
export declare class Usd {
  private constructor();
  /** Makes the type nominal: only usd() makes a Usd. */
  private readonly brand: "Usd";
  equals(other: unknown): boolean;
  /** This amount times a whole number. */
  times(count: number): Usd;
  plus(other: Usd): Usd;
  /** Negative, zero or positive as this amount is less than, equal to or more than [other]. */
  compareTo(other: Usd): number;
  toString(): string;
  toJSON(): string;
}

/** `usd("1.00")` or `usd(1)`: at most two decimal places, never negative. */
export declare function usd(value: string | number): Usd;

/** The bot's access key. Prints as "SecretKey([redacted])"; JSON gives "[redacted]". */
export declare class SecretKey {
  private constructor();
  /** Makes the type nominal: only keyFromEnv() and keyFromFile() make a SecretKey. */
  private readonly brand: "SecretKey";
  toString(): string;
  toJSON(): string;
}

/** Reads the 12 or 24 word access key from an environment variable. */
export declare function keyFromEnv(name: string): SecretKey;
/** Reads the 12 or 24 word access key from a file. */
export declare function keyFromFile(path: string): SecretKey;

export interface Policy {
  /** Default true: payments are checked and reported, never submitted. */
  dryRun?: boolean;
  /** Default $10.00. */
  maxPerPayment?: Usd;
  /** Rolling 24 hours. Default $100.00; at most $1,000.00. */
  maxPerDay?: Usd;
  /** Who can be paid. Only the members of the trigger's chat. */
  payees?: "chat-members";
}

export interface ConnectOptions {
  /** Sent in every call's user agent as `Flipcash/Bot/<botName>`. */
  botName: string;
  key: SecretKey;
  policy?: Policy;
}

/** Logs in and opens the event stream. Signs no payment. */
export declare function connect(options: ConnectOptions): Promise<Bot>;

export type RefusalReason =
  | "dry-run"
  | "over-payment-cap"
  | "over-daily-cap"
  | "payee-not-in-chat"
  | "no-trigger";

export interface Payment {
  /** The chat whose members can be paid. */
  chat: string;
  /** The payee's user id. */
  to: string;
  amount: Usd;
  /** From `trigger.from(...)` on a trigger the bot registered. */
  trigger: TriggerRef;
  /** A repeated key returns the first result and never pays twice. */
  idempotencyKey: string;
}

export declare class SendResult {
  private constructor();
  /** "unknown" means the submit failed after the payment left the bot: it may have landed. */
  readonly status: "sent" | "refused" | "unknown";
  readonly idempotencyKey: string;
  readonly intentId: string | null;
  readonly reason: RefusalReason | null;
  /** True when this key was used before: this is that earlier send's result, not a new payment. */
  readonly replayed: boolean;
}

export declare class User {
  private constructor();
  readonly userId: string;
}

export declare class MessageEvent {
  private constructor();
  readonly chatId: string;
  readonly id: string;
  readonly from: User | null;
  readonly text: string;
  readonly edited: boolean;
}

export declare class ReactionEvent {
  private constructor();
  readonly chatId: string;
  readonly messageId: string;
  readonly emoji: string;
  readonly from: User;
  readonly action: "added" | "removed";
}

/** A paid reaction. Reported only when the actor's earlier total on that emoji is known. */
export declare class BoostEvent {
  private constructor();
  readonly chatId: string;
  readonly messageId: string;
  readonly emoji: string;
  readonly from: User;
  /** This boost. */
  readonly amount: Usd;
  /** The actor's running total on this message and emoji. */
  readonly total: Usd;
}

export declare class PaymentPart {
  private constructor();
  readonly to: User;
  /** Null unless the payment was in USDF. */
  readonly amount: Usd | null;
  readonly nativeAmount: number;
}

export declare class PaymentEvent {
  private constructor();
  readonly chatId: string;
  readonly messageId: string;
  readonly intentId: string;
  readonly from: User | null;
  readonly to: PaymentPart[];
  /** Null unless the payment was in USDF. */
  readonly amount: Usd | null;
  readonly nativeAmount: number;
  readonly currency: string;
}

export declare class RefusedEvent {
  private constructor();
  readonly idempotencyKey: string;
  readonly reason: RefusalReason;
  readonly chatId: string;
  readonly to: string;
  readonly amount: Usd;
}

export declare class ErrorEvent {
  private constructor();
  readonly message: string;
  /** True when the bot stopped, such as when the server refuses the access key. */
  readonly fatal: boolean;
}

export interface BotEvents {
  message: MessageEvent;
  reaction: ReactionEvent;
  boost: BoostEvent;
  payment: PaymentEvent;
  refused: RefusedEvent;
  error: ErrorEvent;
}

export declare class Bot {
  private constructor();
  readonly userId: string;
  readonly triggers: Triggers;
  readonly chats: Chats;
  on<E extends keyof BotEvents>(event: E, handler: (event: BotEvents[E]) => void): this;
  off<E extends keyof BotEvents>(event: E, handler: (event: BotEvents[E]) => void): this;
  send(payment: Payment): Promise<SendResult>;
  /** Pays several members of one chat in one intent. Policy checks the whole batch before signing. */
  sendMany(payments: Payment[]): Promise<SendResult[]>;
  close(): void;
}

export declare class Chats {
  private constructor();
  /** Creates a private group the bot is the first member of. */
  create(options: { name: string; private: true }): Promise<Chat>;
  open(chatId: string): Promise<Chat>;
}

export declare class Chat {
  private constructor();
  readonly id: string;
  post(text: string): Promise<PostedMessage>;
}

export declare class PostedMessage {
  private constructor();
  readonly id: string;
  readonly chatId: string;
}

export declare class Triggers {
  private constructor();
  register(name: string): Trigger;
}

export declare class Trigger {
  private constructor();
  readonly name: string;
  /**
   * `source` is `{ id }` or an SDK event (its `messageId` is the id). A source with a `chatId`,
   * as every event has, makes a TriggerRef that pays only in that chat.
   */
  from(source: { id: string | number; chatId?: string } | { messageId: string; chatId?: string }): TriggerRef;
}

export declare class TriggerRef {
  private constructor();
  /** Makes the type nominal: only trigger.from() makes a TriggerRef. */
  private readonly brand: "TriggerRef";
  readonly name: string;
  readonly id: string;
}
