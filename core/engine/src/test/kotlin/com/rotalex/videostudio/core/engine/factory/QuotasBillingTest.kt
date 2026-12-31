package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QuotasBillingTest {
    private val now = TestFixtures.NOW

    private fun engine(tier: PlanTier = PlanTier.CREATOR): QuotaEngine =
        QuotaEngine(
            IdFactory(3L),
            "acc_test",
            QuotaLimits.fromPlan(PlanCatalog.definition(tier)),
        )

    @Test
    fun `consume until limit then quota error`() {
        val engine = engine(PlanTier.FREE)
        assertTrue(
            engine.consume(QuotaDimension.VIDEOS_PER_MONTH, 10, "usr", null, now).isOk,
        )
        val over =
            engine.consume(
                QuotaDimension.VIDEOS_PER_MONTH,
                1,
                "usr",
                null,
                now,
            )
        // Videos allow overage, so this succeeds but reports overage.
        assertTrue(over.isOk)
        assertEquals(1L, engine.overage(QuotaDimension.VIDEOS_PER_MONTH, now))
        val projectEngine = engine(PlanTier.FREE)
        val blocked =
            projectEngine.consume(
                QuotaDimension.PROJECTS,
                4,
                "usr",
                null,
                now,
            )
        assertFalse(blocked.isOk)
        assertEquals(
            FactoryErrorCode.QUOTA_EXCEEDED,
            blocked.errorOrNull()!!.code,
        )
    }

    @Test
    fun `period usage resets next month, gauges do not`() {
        val engine = engine()
        engine.consume(QuotaDimension.VIDEOS_PER_MONTH, 50, "usr", null, now)
        engine.consume(QuotaDimension.PROJECTS, 5, "usr", null, now)
        val nextMonth = now + 40 * 86_400L
        assertEquals(0L, engine.used(QuotaDimension.VIDEOS_PER_MONTH, nextMonth))
        assertEquals(5L, engine.used(QuotaDimension.PROJECTS, nextMonth))
    }

    @Test
    fun `reserve commit release lifecycle`() {
        val engine = engine(PlanTier.FREE)
        val reservation =
            engine
                .reserve(
                    QuotaDimension.CONCURRENT_RENDERS,
                    1,
                    "vid_1",
                    now,
                    ttlSec = 600,
                ).valueOrNull()!!
        assertEquals(1L, engine.reserved(QuotaDimension.CONCURRENT_RENDERS, now))
        val second =
            engine.reserve(
                QuotaDimension.CONCURRENT_RENDERS,
                1,
                "vid_2",
                now,
            )
        assertFalse(second.isOk)
        assertTrue(
            engine.commitReservation(reservation.id, 1, "usr", now + 60).isOk,
        )
        assertEquals(0L, engine.reserved(QuotaDimension.CONCURRENT_RENDERS, now))
        val third =
            engine
                .reserve(
                    QuotaDimension.RENDER_MINUTES_PER_MONTH,
                    10,
                    "vid_3",
                    now,
                    ttlSec = 60,
                ).valueOrNull()!!
        assertEquals(1, engine.sweepExpired(now + 120))
        assertEquals(
            ReservationStatus.EXPIRED,
            engine
                .reservations()
                .first { it.id == third.id }
                .effectiveStatus(now + 120),
        )
    }

    @Test
    fun `release frees gauge usage`() {
        val engine = engine()
        engine.consume(QuotaDimension.STORAGE_BYTES, 1_000_000, "usr", null, now)
        engine.release(QuotaDimension.STORAGE_BYTES, 400_000, "usr", null, now)
        assertEquals(600_000L, engine.used(QuotaDimension.STORAGE_BYTES, now))
        engine.release(QuotaDimension.STORAGE_BYTES, 9_999_999, "usr", null, now)
        assertEquals(0L, engine.used(QuotaDimension.STORAGE_BYTES, now))
    }

    @Test
    fun `status fractions and soft threshold`() {
        val engine = engine(PlanTier.FREE)
        engine.consume(QuotaDimension.PROJECTS, 3, "usr", null, now)
        val status = engine.status(QuotaDimension.PROJECTS, now)
        assertEquals(100, status.percentUsed)
        assertTrue(status.isAtLimit)
        assertFalse(status.canConsume(1))
        assertTrue(status.describe().contains("Projects"))
        val unlimited =
            engine(PlanTier.INTERNAL)
                .status(QuotaDimension.PROJECTS, now)
        assertTrue(unlimited.unlimited)
        assertTrue(unlimited.canConsume(1_000_000))
    }

    @Test
    fun `alerts fire once per threshold crossing`() {
        val engine = engine(PlanTier.FREE)
        engine.consume(QuotaDimension.VIDEOS_PER_MONTH, 9, "usr", null, now)
        val alerts =
            engine.alerts(
                now,
                listOf(70, 90, 100),
                mapOf(QuotaDimension.VIDEOS_PER_MONTH to 50),
            )
        val videoAlerts =
            alerts.filter {
                it.dimension == QuotaDimension.VIDEOS_PER_MONTH
            }
        assertEquals(2, videoAlerts.size) // 70 and 90
        val again =
            engine
                .alerts(
                    now,
                    listOf(70, 90, 100),
                    mapOf(QuotaDimension.VIDEOS_PER_MONTH to 90),
                ).filter { it.dimension == QuotaDimension.VIDEOS_PER_MONTH }
        assertTrue(again.isEmpty())
    }

    @Test
    fun `forecast exhaustion inside period`() {
        val engine = engine(PlanTier.FREE)
        val period = engine.periodFor(now)
        val dayIntoPeriod = period.startEpochSec + 86_400L
        engine.consume(
            QuotaDimension.VIDEOS_PER_MONTH,
            5,
            "usr",
            null,
            dayIntoPeriod,
        )
        val forecast =
            engine.forecastExhaustion(
                QuotaDimension.VIDEOS_PER_MONTH,
                dayIntoPeriod,
            )
        assertNotNull(forecast)
        assertTrue(forecast!! < period.endEpochSec)
        assertNull(
            engine(PlanTier.INTERNAL)
                .forecastExhaustion(QuotaDimension.VIDEOS_PER_MONTH, now),
        )
    }

    @Test
    fun `usage attribution by actor and resource`() {
        val engine = engine()
        engine.consume(QuotaDimension.RENDER_MINUTES_PER_MONTH, 10, "usr_a", "vid_1", now)
        engine.consume(QuotaDimension.RENDER_MINUTES_PER_MONTH, 5, "usr_b", "vid_1", now)
        val byActor =
            engine.usageByActor(
                QuotaDimension.RENDER_MINUTES_PER_MONTH,
                now,
            )
        assertEquals(10L, byActor["usr_a"])
        assertEquals(
            15L,
            engine.usageByResource(
                QuotaDimension.RENDER_MINUTES_PER_MONTH,
            )["vid_1"],
        )
    }

    @Test
    fun `quota simulation recommends plan`() {
        val workload =
            QuotaSimulation.PlannedWorkload(
                videosPerMonth = 90,
                avgRenderMinutesPerVideo = 2.0,
                avgStorageMbPerVideo = 50.0,
                exportsPerMonth = 90,
                seats = 2,
                projects = 10,
            )
        val result = QuotaSimulation.simulate(workload, PlanTier.FREE)
        assertFalse(result.fits)
        assertNotNull(result.recommendedPlan)
        assertEquals(PlanTier.CREATOR, result.recommendedPlan!!.tier)
        val fits = QuotaSimulation.simulate(workload, PlanTier.STUDIO)
        assertTrue(fits.fits)
    }

    @Test
    fun `subscription pricing seats and renewal`() {
        val ids = IdFactory(8L)
        val period = FactoryTime.anchoredPeriod(now, 1)
        val subscription =
            Subscription(
                id = ids.next(IdKind.SUBSCRIPTION),
                accountId = "acc_test",
                planTier = PlanTier.STUDIO,
                cycle = BillingCycle.MONTHLY,
                status = SubscriptionStatus.ACTIVE,
                currentPeriod = period,
                seatsPurchased = 12,
            )
        assertEquals(2, subscription.extraSeats())
        assertEquals(Money(3900 + 1800, "USD"), subscription.totalPeriodPrice())
        val renewed = subscription.renew(period.endEpochSec)
        assertEquals(period.endEpochSec, renewed.currentPeriod.startEpochSec)
        assertTrue(renewed.currentPeriod.endEpochSec > period.endEpochSec)
        val canceling = subscription.cancel(now, immediate = false)
        val expired = canceling.renew(period.endEpochSec)
        assertEquals(SubscriptionStatus.EXPIRED, expired.status)
    }

    @Test
    fun `invoice totals tax and overdue`() {
        val ids = IdFactory(9L)
        val invoice =
            Invoice(
                id = ids.next(IdKind.INVOICE),
                accountId = "acc_test",
                subscriptionId = null,
                number = InvoiceNumbering.format(2027, 42),
                status = InvoiceStatus.OPEN,
                lines =
                    listOf(
                        InvoiceLine("Studio plan", 1, Money(3900, "USD")),
                        InvoiceLine("Extra seats", 2, Money(900, "USD")),
                    ),
                taxPercent = 21,
                issuedAtEpochSec = now,
                dueAtEpochSec = now + 14 * 86_400L,
            )
        assertEquals("VS-2027-000042", invoice.number)
        assertEquals(Money(5700, "USD"), invoice.subtotal())
        assertEquals(Money(1197, "USD"), invoice.tax())
        assertEquals(Money(6897, "USD"), invoice.total())
        assertFalse(invoice.isOverdue(now))
        assertTrue(invoice.isOverdue(now + 15 * 86_400L))
        assertEquals(1L, invoice.daysOverdue(now + 15 * 86_400L))
        val paid = invoice.pay(now + 100)
        assertEquals(InvoiceStatus.PAID, paid.status)
        assertTrue(invoice.renderText().contains("Total USD 68.97"))
        assertEquals(2027 to 42, InvoiceNumbering.parse(invoice.number))
    }

    @Test
    fun `dunning ladder`() {
        assertEquals(DunningPolicy.Stage.NONE, DunningPolicy.stageFor(0))
        assertEquals(DunningPolicy.Stage.REMINDER, DunningPolicy.stageFor(2))
        assertEquals(DunningPolicy.Stage.READ_ONLY, DunningPolicy.stageFor(10))
        assertEquals(DunningPolicy.Stage.SUSPEND, DunningPolicy.stageFor(20))
        assertTrue(DunningPolicy.canRender(DunningPolicy.Stage.RETRY))
        assertFalse(DunningPolicy.canRender(DunningPolicy.Stage.READ_ONLY))
        assertEquals(
            AccountStatus.SUSPENDED,
            DunningPolicy.accountStatusFor(
                DunningPolicy.Stage.SUSPEND,
                AccountStatus.PAST_DUE,
            ),
        )
    }

    @Test
    fun `mrr computation`() {
        val ids = IdFactory(10L)
        val period = FactoryTime.anchoredPeriod(now, 1)

        fun sub(
            tier: PlanTier,
            cycle: BillingCycle,
        ) = Subscription(
            id = ids.next(IdKind.SUBSCRIPTION),
            accountId = "acc_test",
            planTier = tier,
            cycle = cycle,
            status = SubscriptionStatus.ACTIVE,
            currentPeriod = period,
        )
        val subs =
            listOf(
                sub(PlanTier.STUDIO, BillingCycle.MONTHLY),
                sub(PlanTier.CREATOR, BillingCycle.ANNUAL),
            )
        // 3900 + 12000/12 = 4900
        assertEquals(Money(4900, "USD"), BillingMath.monthlyRecurringRevenue(subs))
        assertEquals(0.5, BillingMath.conversionRate(10, 5), 0.001)
    }
}
