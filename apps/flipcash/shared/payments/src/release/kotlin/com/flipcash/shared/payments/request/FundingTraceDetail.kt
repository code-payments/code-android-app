package com.flipcash.shared.payments.request

/**
 * A release build's trace lines reach crash reports as Bugsnag breadcrumbs, so it logs counts and
 * verdicts only ([FundingTrace.aggregateLine]): no currency, balance or amount.
 */
internal const val DETAILED_FUNDING_TRACE = false
