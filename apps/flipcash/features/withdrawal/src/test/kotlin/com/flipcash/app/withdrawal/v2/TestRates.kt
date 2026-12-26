package com.flipcash.app.withdrawal.v2

import com.flipcash.app.tokens.Rational

/** USD: one display unit per dollar. */
internal val AT_PAR: Rational = Rational.parse("1")!!

/** CAD at 1.40 per USD, the rate the review's CA$300 example uses. */
internal val AT_1_40: Rational = Rational.parse("1.4")!!
