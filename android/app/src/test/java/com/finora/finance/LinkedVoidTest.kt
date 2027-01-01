package com.finora.finance

import com.finora.finance.data.local.*
import com.finora.finance.domain.engine.DebtCancelPolicy
import com.finora.finance.domain.engine.PlanningEngine
import com.finora.finance.domain.engine.VoidPolicy
import com.finora.finance.domain.engine.VoidPolicy.Linked
import com.finora.finance.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Linked VOID reversal (debt / savings goal / bill cycle) and legacy v3 snooze fallback. Pure JVM. */
class LinkedVoidTest {
    private val jkt = ZoneId.of("Asia/Jakarta")
    private fun ms(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 9, 0, 0, 0, jkt).toInstant().toEpochMilli()
    private val t0 = ms(2027, 1, 15)

    private fun <T> ok(l: Linked<T>): T = (l as? Linked.Ok)?.value ?: fail("rejected: ${(l as Linked.Rejected).reason}").let { error("unreachable") }

    private fun debt(paid: Long = 400L, interest: Long = 30L, principal: Long = 1000L) = DebtEntity(
        "d1", DebtDirection.BORROWED, "Budi", principalAmount = principal, paidPrincipalAmount = paid,
        interestPaidOrReceived = interest, accountId = "a", createdAt = t0, updatedAt = t0, isSettled = paid >= principal
    )
    private fun tx(type: TransactionType, amount: Long) = TransactionEntity(
        "t1", type, TransactionStatus.POSTED, amount, accountId = "a", description = "x", dateMillis = t0, postingKey = "pk", createdAt = t0, updatedAt = t0
    )

    @Test fun debtPrincipalVoidReducesPaidAndReopensSettledDebt() {
        val settled = debt(paid = 1000L)
        assertTrue(settled.isSettled)
        val after = ok(VoidPolicy.debtAfterVoid(settled, tx(TransactionType.DEBT_REPAY_PRINCIPAL, 300L), 1L))
        assertEquals(700L, after.paidPrincipalAmount); assertFalse(after.isSettled); assertEquals(30L, after.interestPaidOrReceived)
    }

    @Test fun debtVoidThenUnvoidRoundTripsExactly() {
        val d = debt(); val t = tx(TransactionType.DEBT_REPAY_PRINCIPAL, 150L)
        val back = ok(VoidPolicy.debtAfterUnvoid(ok(VoidPolicy.debtAfterVoid(d, t, 1L)), t, 2L))
        assertEquals(d.copy(updatedAt = 2L), back)
    }

    @Test fun debtInterestVoidOnlyTouchesInterest() {
        val after = ok(VoidPolicy.debtAfterVoid(debt(), tx(TransactionType.DEBT_INTEREST_PAID, 10L), 1L))
        assertEquals(20L, after.interestPaidOrReceived); assertEquals(400L, after.paidPrincipalAmount)
    }

    @Test fun debtVoidRejectsNegativeAndUnvoidRejectsOverpay() {
        assertTrue(VoidPolicy.debtAfterVoid(debt(paid = 100L), tx(TransactionType.DEBT_REPAY_PRINCIPAL, 200L), 1L) is Linked.Rejected)
        assertTrue(VoidPolicy.debtAfterUnvoid(debt(paid = 900L), tx(TransactionType.DEBT_REPAY_PRINCIPAL, 200L), 1L) is Linked.Rejected)
    }

    @Test fun receivableTypesBehaveLikeDebtTypes() {
        val after = ok(VoidPolicy.debtAfterVoid(debt(), tx(TransactionType.RECEIVABLE_REPAY_PRINCIPAL, 100L), 1L))
        assertEquals(300L, after.paidPrincipalAmount)
    }

    private fun goal(cur: Long, target: Long = 1000L) = SavingsGoalEntity("g1", "Liburan", "x", target, cur, createdAt = t0, updatedAt = t0, isCompleted = cur >= target)

    @Test fun goalContributionVoidSubtractsAndRecomputesCompletion() {
        val after = ok(VoidPolicy.goalAfterVoid(goal(1000L), 200L, false, 1L))
        assertEquals(800L, after.currentAmount); assertFalse(after.isCompleted)
        assertEquals(1000L, ok(VoidPolicy.goalAfterUnvoid(after, 200L, false, 2L)).currentAmount)
    }

    @Test fun goalWithdrawalVoidAddsBackAndRejectsWhenInsufficient() {
        assertEquals(700L, ok(VoidPolicy.goalAfterVoid(goal(500L), 200L, true, 1L)).currentAmount)
        assertTrue(VoidPolicy.goalAfterVoid(goal(100L), 200L, false, 1L) is Linked.Rejected)   // later withdrawal consumed it
        assertTrue(VoidPolicy.goalAfterUnvoid(goal(100L), 200L, true, 1L) is Linked.Rejected)
    }

    private fun sub(due: Long, cycle: SubscriptionCycle = SubscriptionCycle.MONTHLY, anchor: Int = 0, paid: String? = null, snooze: Long? = null) =
        SubscriptionBillEntity("s1", "Musik", SubscriptionKind.SUBSCRIPTION, 100L, cycle, accountId = "a", nextDueMillis = due,
            lastPaidCycleKey = paid, createdAt = t0, updatedAt = t0, anchorDay = anchor, snoozedUntilMillis = snooze)
    private fun payTx(s: SubscriptionBillEntity, key: String) =
        tx(TransactionType.EXPENSE, 100L).copy(subscriptionBillId = s.id, postingKey = "sub:${s.id}:$key")

    @Test fun billPaymentVoidRestoresOriginalDueDateAndClearsPaidMarker() {
        val due = ms(2027, 3, 31)
        val before = sub(due, anchor = 31, snooze = due + 86_400_000L)
        val key = PlanningEngine.subscriptionCycleKey(before)
        val paid = PlanningEngine.advanceSubscriptionAfterPayment(before, key, 1L)
        assertEquals(ms(2027, 4, 30), paid.nextDueMillis)
        val reversed = ok(VoidPolicy.subscriptionAfterVoid(paid, payTx(before, key), 2L))
        assertEquals(due, reversed.nextDueMillis); assertNull(reversed.lastPaidCycleKey); assertEquals(31, reversed.anchorDay)
        assertEquals(key, PlanningEngine.subscriptionCycleKey(reversed))
    }

    @Test fun billPaymentUnvoidReadvancesFromOriginalCycleOnce() {
        val due = ms(2027, 1, 31)
        val s0 = sub(due, anchor = 31); val key = PlanningEngine.subscriptionCycleKey(s0)
        val paid = PlanningEngine.advanceSubscriptionAfterPayment(s0, key, 1L)
        val reversed = ok(VoidPolicy.subscriptionAfterVoid(paid, payTx(s0, key), 2L))
        val restored = ok(VoidPolicy.subscriptionAfterUnvoid(reversed, payTx(s0, key), 3L))
        assertEquals(paid.nextDueMillis, restored.nextDueMillis); assertEquals(key, restored.lastPaidCycleKey)
        // no double reversal / double restore
        assertTrue(VoidPolicy.subscriptionAfterUnvoid(restored, payTx(s0, key), 4L) is Linked.Rejected)
        assertTrue(VoidPolicy.subscriptionAfterVoid(reversed, payTx(s0, key), 4L) is Linked.Rejected)
    }

    @Test fun onlyMostRecentPaidCycleCanBeVoided() {
        val s0 = sub(ms(2027, 1, 10), anchor = 10); val k1 = PlanningEngine.subscriptionCycleKey(s0)
        val p1 = PlanningEngine.advanceSubscriptionAfterPayment(s0, k1, 1L)
        val k2 = PlanningEngine.subscriptionCycleKey(p1)
        val p2 = PlanningEngine.advanceSubscriptionAfterPayment(p1, k2, 2L)
        assertTrue(VoidPolicy.subscriptionAfterVoid(p2, payTx(s0, k1), 3L) is Linked.Rejected)
        assertTrue(VoidPolicy.subscriptionAfterVoid(p2, payTx(s0, k2), 3L) is Linked.Ok)
    }

    @Test fun previousDueIsExactInverseForAllCyclesOrNull() {
        for (c in SubscriptionCycle.values()) {
            val d = ms(2027, 5, 31)
            val next = PlanningEngine.computeNextDueMillis(d, c, 14, 31)
            assertEquals("cycle $c", d, PlanningEngine.previousDueMillis(next, c, 14, 31))
        }
        // anchor 31 cannot be inverted from a date that is not reachable: null instead of a guess
        assertNull(PlanningEngine.previousDueMillis(ms(2027, 3, 15), SubscriptionCycle.MONTHLY, null, 31))
    }

    // ---- legacy v3 snooze fallback (decision 4.3) ----
    @Test fun legacyShiftedSnoozeIsTreatedAsOriginalDueDateWithoutInventedHistory() {
        // v3 snooze moved nextDueMillis by +24h and left no marker; v4 migration keeps the value and leaves snoozedUntilMillis NULL.
        val shifted = sub(ms(2027, 2, 2) + 0L, anchor = 0)
        assertNull(shifted.snoozedUntilMillis)
        assertEquals(shifted.nextDueMillis, PlanningEngine.effectiveDueMillis(shifted))
        assertEquals(PlanningEngine.subscriptionCycleKey(shifted), PlanningEngine.computeSubscriptionCycleKey(shifted.nextDueMillis, shifted.cycle))
        // anchor resolves deterministically from the stored date (day 2), never from any guessed pre-snooze date
        assertEquals(2, PlanningEngine.subscriptionAnchorDay(shifted))
        // a NEW snooze on this row changes only snoozedUntilMillis
        val s2 = PlanningEngine.snoozeSubscription(shifted, 86_400_000L, 5L)
        assertEquals(shifted.nextDueMillis, s2.nextDueMillis); assertEquals(shifted.nextDueMillis + 86_400_000L, s2.snoozedUntilMillis)
    }

    @Test fun snoozeIsIdempotentPerIntentAndClearedByPayment() {
        val s0 = sub(ms(2027, 6, 5), anchor = 5)
        val snoozed = PlanningEngine.snoozeSubscription(s0, 86_400_000L, 1L)
        assertEquals(s0.nextDueMillis, snoozed.nextDueMillis)
        val key = PlanningEngine.subscriptionCycleKey(snoozed)
        assertEquals(key, PlanningEngine.subscriptionCycleKey(s0))
        assertNull(PlanningEngine.advanceSubscriptionAfterPayment(snoozed, key, 2L).snoozedUntilMillis)
    }

    @Test fun cycleKeyParsingSurvivesRepaymentSuffix() {
        val s0 = sub(ms(2027, 1, 10))
        assertEquals("2027-01", VoidPolicy.cycleKeyOf(payTx(s0, "2027-01")))
        assertEquals("2027-01", VoidPolicy.cycleKeyOf(tx(TransactionType.EXPENSE, 1L).copy(subscriptionBillId = "s1", postingKey = "sub:s1:2027-01:r2")))
        assertNull(VoidPolicy.cycleKeyOf(tx(TransactionType.EXPENSE, 1L)))
    }

    // ---- Cancel Debt policy ----
    @Test fun cancelDebtPolicyAcceptsOnlyUnpaidActiveDebt() {
        val d = debt(paid = 0L, interest = 0L)
        assertNull(com.finora.finance.domain.engine.DebtCancelPolicy.blockReason(d, 0, 0))
        assertNotNull(com.finora.finance.domain.engine.DebtCancelPolicy.blockReason(d, 1, 0))
        assertNotNull(com.finora.finance.domain.engine.DebtCancelPolicy.blockReason(d, 3, 0))
        assertNotNull(com.finora.finance.domain.engine.DebtCancelPolicy.blockReason(d, 0, 1))
        assertNotNull(com.finora.finance.domain.engine.DebtCancelPolicy.blockReason(debt(paid = 10L, interest = 0L), 0, 0))
        assertTrue(com.finora.finance.domain.engine.DebtCancelPolicy.blockReason(debt(paid = 10L), 1, 0)!!.contains("riwayat pembayaran"))
    }

    @Test fun restoreMarkerViolationAcceptsOnlyAppShapedCancelledDebts() {
        val base = DebtEntity(id = "d", direction = DebtDirection.LENT, counterpartyName = "X", principalAmount = 300_000L,
            paidPrincipalAmount = 0L, interestPaidOrReceived = 0L, accountId = "a", createdAt = 1L, updatedAt = 1L)
        val legit = DebtCancelPolicy.cancelled(base, "salah catat", 5L)
        assertNull(DebtCancelPolicy.restoreMarkerViolation(legit, 0))
        // legit shape but a payment row exists -> forged
        assertNotNull(DebtCancelPolicy.restoreMarkerViolation(legit, 1))
        // ordinary settled debt (paid via payments) carrying a forged marker
        val forgedPaid = base.copy(paidPrincipalAmount = 300_000L, isSettled = true, notes = DebtCancelPolicy.MARKER + " palsu")
        assertNotNull(DebtCancelPolicy.restoreMarkerViolation(forgedPaid, 2))
        // marker on an active debt
        assertNotNull(DebtCancelPolicy.restoreMarkerViolation(base.copy(notes = DebtCancelPolicy.MARKER + " aktif"), 0))
        // settled but paid != principal, or interest != 0
        assertNotNull(DebtCancelPolicy.restoreMarkerViolation(legit.copy(paidPrincipalAmount = 100L), 0))
        assertNotNull(DebtCancelPolicy.restoreMarkerViolation(legit.copy(interestPaidOrReceived = 10L), 0))
        // no marker -> never a violation, including ordinary settled debts and legacy notes
        assertNull(DebtCancelPolicy.restoreMarkerViolation(base.copy(notes = "catatan biasa"), 0))
        assertNull(DebtCancelPolicy.restoreMarkerViolation(base.copy(paidPrincipalAmount = 300_000L, isSettled = true), 3))
        assertNull(DebtCancelPolicy.restoreMarkerViolation(base.copy(notes = "tengah [DIBATALKAN] bukan awalan"), 0))
    }

    @Test fun userNotesCannotSpoofCancelledMarker() {
        assertNotNull(DebtCancelPolicy.userNotesBlockReason("[DIBATALKAN] palsu"))
        assertNotNull(DebtCancelPolicy.userNotesBlockReason("   [DIBATALKAN]"))
        assertNull(DebtCancelPolicy.userNotesBlockReason("catatan biasa [DIBATALKAN] di tengah"))
        assertNull(DebtCancelPolicy.userNotesBlockReason(""))
    }

    @Test fun cancelledDebtHasZeroOutstandingIsSettledAndCannotBeCancelledAgain() {
        val p = com.finora.finance.domain.engine.DebtCancelPolicy
        val c = p.cancelled(debt(paid = 0L, interest = 0L), "salah catat", 5L)
        assertTrue(p.isCancelled(c)); assertEquals(0L, c.principalAmount - c.paidPrincipalAmount); assertTrue(c.principalAmount > 0L); assertTrue(c.isSettled)
        assertTrue(c.notes.startsWith(p.MARKER)); assertTrue(c.notes.contains("salah catat"))
        assertNotNull(p.blockReason(c, 0, 0))
        assertFalse(p.isCancelled(debt()))
    }

    @Test fun originationVoidAllowedOnlyWithExplicitFlagAndNeverUnvoidable() {
        val o = tx(TransactionType.DEBT_BORROW, 500L)
        assertNotNull(VoidPolicy.voidBlockReason(o))
        assertNull(VoidPolicy.voidBlockReason(o, allowDebtOrigination = true))
        val voided = o.copy(status = TransactionStatus.VOIDED)
        assertNotNull(VoidPolicy.unvoidBlockReason(voided, null, 0L, false, true))
    }
}
