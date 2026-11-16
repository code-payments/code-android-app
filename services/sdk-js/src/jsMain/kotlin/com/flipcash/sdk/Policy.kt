package com.flipcash.sdk

/** Why a payment was not sent. [wire] is the string bots see in `refused` events and results. */
internal enum class RefusalReason(val wire: String) {
    NoTrigger("no-trigger"),
    PayeeNotInChat("payee-not-in-chat"),
    OverPaymentCap("over-payment-cap"),
    OverDailyCap("over-daily-cap"),
    DryRun("dry-run"),
}

/**
 * The payment policy from `connect({ policy })`. Every field is optional; the defaults never move
 * money: [dryRun] is on, and the caps are $10 a payment and $100 a rolling 24 hours.
 */
internal class PolicyConfig(
    val dryRun: Boolean = true,
    val maxPerPayment: Usd = DEFAULT_MAX_PER_PAYMENT,
    val maxPerDay: Usd = DEFAULT_MAX_PER_DAY,
) {
    init {
        require(maxPerPayment.cents > 0) { "policy.maxPerPayment must be more than $0.00" }
        require(maxPerDay.cents > 0) { "policy.maxPerDay must be more than $0.00" }
        require(maxPerPayment.cents <= maxPerDay.cents) { "policy.maxPerPayment ($maxPerPayment) is more than policy.maxPerDay ($maxPerDay)" }
        require(maxPerDay.cents <= MAX_PER_DAY_CEILING.cents) {
            "policy.maxPerDay ($maxPerDay) is over the SDK's ceiling of $MAX_PER_DAY_CEILING a rolling 24 hours"
        }
    }

    companion object {
        val DEFAULT_MAX_PER_PAYMENT = Usd(10_00)
        val DEFAULT_MAX_PER_DAY = Usd(100_00)

        /** Well below the $5,000 daily AML limit, so no bot policy can approach it. */
        val MAX_PER_DAY_CEILING = Usd(1_000_00)

        private val KNOWN = setOf("dryRun", "maxPerPayment", "maxPerDay", "payees")

        /** Reads `connect({ policy })`. Unknown fields throw, so a misspelt cap can't fall back to a default. */
        fun from(policy: dynamic): PolicyConfig {
            if (policy == null || policy == undefined) return PolicyConfig()
            require(jsTypeOf(policy) == "object") { "policy must be an object" }
            val unknown = objectKeys(policy).filterNot { it in KNOWN }
            require(unknown.isEmpty()) { "policy has unknown fields: ${unknown.joinToString()}" }
            val dryRun: dynamic = policy.dryRun
            require(dryRun == undefined || jsTypeOf(dryRun) == "boolean") { "policy.dryRun must be true or false" }
            val payees: dynamic = policy.payees
            require(payees == undefined || payees == "chat-members") { "policy.payees supports only \"chat-members\"" }
            return PolicyConfig(
                dryRun = if (dryRun == undefined) true else dryRun.unsafeCast<Boolean>(),
                maxPerPayment = usdField(policy.maxPerPayment, "policy.maxPerPayment") ?: DEFAULT_MAX_PER_PAYMENT,
                maxPerDay = usdField(policy.maxPerDay, "policy.maxPerDay") ?: DEFAULT_MAX_PER_DAY,
            )
        }
    }
}

internal fun usdField(value: dynamic, name: String): Usd? {
    if (value == undefined) return null
    require(value is Usd) { "$name must be a usd() amount" }
    return value.unsafeCast<Usd>()
}

internal fun objectKeys(value: dynamic): List<String> =
    js("Object").keys(value).unsafeCast<Array<String>>().toList()
