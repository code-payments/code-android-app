package com.flipcash.app.messenger.internal.request

import com.flipcash.app.messenger.internal.request.RequestCreateStep.Amount
import com.flipcash.app.messenger.internal.request.RequestCreateStep.Review
import com.flipcash.app.messenger.internal.request.RequestCreateStep.Title
import com.flipcash.app.messenger.internal.request.RequestSharedPart.Headline
import com.flipcash.app.messenger.internal.request.RequestSharedPart.Label
import com.flipcash.app.messenger.internal.request.RequestSharedPart.Surface
import com.flipcash.app.messenger.internal.request.RequestSharedPart.Value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class RequestSharedPartsTest {

    @Test
    fun `the amount carries from the keypad to the page after it, either way`() {
        assertEquals(setOf(Value), requestSharedParts(Amount, Title))
        assertEquals(setOf(Value), requestSharedParts(Title, Amount))
        // A tip DM skips the title: the keypad's amount is the ticket's headline.
        assertEquals(setOf(Value), requestSharedParts(Amount, Review))
        assertEquals(setOf(Value), requestSharedParts(Review, Amount))
    }

    @Test
    fun `the ticket's head carries between the title card and the review, either way`() {
        val head = setOf(Label, Headline, RequestSharedPart.Title, Surface)
        assertEquals(head, requestSharedParts(Title, Review))
        assertEquals(head, requestSharedParts(Review, Title))
    }

    @Test
    fun `the title card shares its amount or its head, never both at once`() {
        // Both would nest the value inside the moving headline.
        val withKeypad = requestSharedParts(Title, Amount)
        val withReview = requestSharedParts(Title, Review)
        assertEquals(emptySet(), withKeypad intersect withReview)
        assertEquals(false, Value in withReview)
        assertEquals(false, Headline in withKeypad)
    }

    @Test
    fun `a page at rest shares nothing`() {
        RequestCreateStep.entries.forEach { step ->
            assertEquals(emptySet(), requestSharedParts(step, null), "$step at rest")
            assertEquals(emptySet(), requestSharedParts(step, step), "$step with itself")
        }
    }

    @Test
    fun `a different amount or title is a different key, so it is not morphed`() {
        assertEquals(RequestShareKey.Value("$5.00"), RequestShareKey.Value("$5.00"))
        assertNotEquals(RequestShareKey.Value("$5.00"), RequestShareKey.Value("$6.00"))
        // The review shows the title trimmed: one typed with a trailing space matches nothing.
        assertNotEquals(RequestShareKey.Title("Pizza "), RequestShareKey.Title("Pizza"))
        assertNotEquals<RequestShareKey>(RequestShareKey.Headline("$5.00 each"), RequestShareKey.Value("$5.00"))
    }

    @Test
    fun `a headline splits around its value, keeping each on its own`() {
        assertEquals(SplitHeadline("", "$5.00", " each"), splitHeadline("$5.00 each", "$5.00"))
        // A locale that puts the word first.
        assertEquals(SplitHeadline("je ", "5,00 €", ""), splitHeadline("je 5,00 €", "5,00 €"))
    }

    @Test
    fun `a headline without its value, or with none, does not split`() {
        assertNull(splitHeadline("$5.00 each", "$6.00"))
        assertNull(splitHeadline("$5.00 each", ""))
    }

    @Test
    fun `a typed title keys the same as the draft's trimmed title`() {
        val typed = " Pizza night  "
        assertEquals(RequestShareKey.Title(CollectionTitle.validated(typed)!!), RequestShareKey.Title.of(typed))
        assertNull(RequestShareKey.Title.of("   "))
    }
}
