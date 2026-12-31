package com.rotalex.videostudio.core.engine.factory

enum class BillingCycle { MONTHLY, ANNUAL }

enum class SubscriptionStatus { TRIALING, ACTIVE, PAST_DUE, CANCELED, EXPIRED }

data class Subscription(
    val id: String,
    val accountId: String,
    val planTier: PlanTier,
    val cycle: BillingCycle,
    val status: SubscriptionStatus,
    val currentPeriod: TimeWindow,
    val trialEndsAtEpochSec: Long? = null,
    val cancelAtPeriodEnd: Boolean = false,
    val canceledAtEpochSec: Long? = null,
    val seatsPurchased: Int = 1,
    val currency: String = "USD",
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.SUBSCRIPTION)) { "malformed subscription id" }
        require(seatsPurchased >= 1) { "at least one seat" }
        require(currency.length == 3) { "currency must be alpha-3" }
    }

    fun plan(): PlanDefinition = PlanCatalog.definition(planTier)

    fun periodPrice(): Money =
        when (cycle) {
            BillingCycle.MONTHLY -> plan().monthlyPrice
            BillingCycle.ANNUAL -> plan().annualPrice()
        }

    fun extraSeats(): Int = maxOf(0, seatsPurchased - plan().includedSeats)

    fun seatPricePerPeriod(): Money {
        val monthlyPerSeat =
            when (planTier) {
                PlanTier.FREE -> 0L
                PlanTier.CREATOR -> 600L
                PlanTier.STUDIO -> 900L
                PlanTier.AGENCY -> 1_200L
                PlanTier.ENTERPRISE -> 1_500L
                PlanTier.INTERNAL -> 0L
            }
        val perPeriod = if (cycle == BillingCycle.ANNUAL) monthlyPerSeat * 10 else monthlyPerSeat
        return Money(perPeriod * extraSeats(), currency)
    }

    fun totalPeriodPrice(): Money = periodPrice() + seatPricePerPeriod()

    fun isTrialActive(nowEpochSec: Long): Boolean =
        status == SubscriptionStatus.TRIALING &&
            (trialEndsAtEpochSec ?: 0L) > nowEpochSec

    fun daysLeftInPeriod(nowEpochSec: Long): Long = maxOf(0L, (currentPeriod.endEpochSec - nowEpochSec) / 86_400L)

    fun renew(nowEpochSec: Long): Subscription {
        check(
            status == SubscriptionStatus.ACTIVE ||
                status == SubscriptionStatus.TRIALING ||
                status == SubscriptionStatus.PAST_DUE,
        ) { "cannot renew $status subscription" }
        if (cancelAtPeriodEnd) {
            return copy(
                status = SubscriptionStatus.EXPIRED,
                canceledAtEpochSec = nowEpochSec,
                revision = revision.next(),
            )
        }
        val startDate = FactoryTime.fromEpochSec(currentPeriod.endEpochSec).date
        val months = if (cycle == BillingCycle.ANNUAL) 12 else 1
        val endDate = startDate.plusMonths(months)
        return copy(
            status = SubscriptionStatus.ACTIVE,
            currentPeriod =
                TimeWindow(
                    currentPeriod.endEpochSec,
                    endDate.toEpochDay() * FactoryTime.SECONDS_PER_DAY,
                ),
            trialEndsAtEpochSec = null,
            revision = revision.next(),
        )
    }

    fun cancel(
        nowEpochSec: Long,
        immediate: Boolean,
    ): Subscription =
        if (immediate) {
            copy(
                status = SubscriptionStatus.CANCELED,
                cancelAtPeriodEnd = false,
                canceledAtEpochSec = nowEpochSec,
                revision = revision.next(),
            )
        } else {
            copy(cancelAtPeriodEnd = true, revision = revision.next())
        }

    fun uncancel(): Subscription {
        check(cancelAtPeriodEnd && status != SubscriptionStatus.CANCELED) {
            "nothing to uncancel"
        }
        return copy(cancelAtPeriodEnd = false, revision = revision.next())
    }

    fun markPastDue(): Subscription = copy(status = SubscriptionStatus.PAST_DUE, revision = revision.next())

    fun markPaid(): Subscription = copy(status = SubscriptionStatus.ACTIVE, revision = revision.next())
}

enum class InvoiceStatus { DRAFT, OPEN, PAID, VOID, UNCOLLECTIBLE }

data class InvoiceLine(
    val description: String,
    val quantity: Int,
    val unitPrice: Money,
    val dimension: QuotaDimension? = null,
) {
    init {
        require(quantity >= 0) { "quantity must not be negative" }
    }

    fun total(): Money = unitPrice.times(quantity)
}

data class Invoice(
    val id: String,
    val accountId: String,
    val subscriptionId: String?,
    val number: String,
    val status: InvoiceStatus,
    val lines: List<InvoiceLine>,
    val taxPercent: Int,
    val issuedAtEpochSec: Long,
    val dueAtEpochSec: Long,
    val paidAtEpochSec: Long? = null,
    val currency: String = "USD",
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.INVOICE)) { "malformed invoice id" }
        require(lines.isNotEmpty()) { "invoice needs at least one line" }
        require(taxPercent in 0..60) { "tax percent out of range" }
        require(dueAtEpochSec >= issuedAtEpochSec) { "due before issued" }
    }

    fun subtotal(): Money = lines.fold(Money.zero(currency)) { acc, line -> acc + line.total() }

    fun tax(): Money = subtotal().percent(taxPercent)

    fun total(): Money = subtotal() + tax()

    fun isOverdue(nowEpochSec: Long): Boolean = status == InvoiceStatus.OPEN && nowEpochSec > dueAtEpochSec

    fun daysOverdue(nowEpochSec: Long): Long = if (isOverdue(nowEpochSec)) (nowEpochSec - dueAtEpochSec) / 86_400L else 0L

    fun pay(nowEpochSec: Long): Invoice {
        check(status == InvoiceStatus.OPEN) { "only open invoices can be paid" }
        return copy(status = InvoiceStatus.PAID, paidAtEpochSec = nowEpochSec)
    }

    fun void(): Invoice {
        check(status == InvoiceStatus.DRAFT || status == InvoiceStatus.OPEN) {
            "only draft/open invoices can be voided"
        }
        return copy(status = InvoiceStatus.VOID)
    }

    fun renderText(): String =
        buildString {
            appendLine("Invoice $number")
            appendLine("Issued ${FactoryTime.formatEpochSec(issuedAtEpochSec)}")
            appendLine("Due ${FactoryTime.formatEpochSec(dueAtEpochSec)}")
            for (line in lines) {
                appendLine(
                    "- ${line.description} x${line.quantity} @ " +
                        "${line.unitPrice.format()} = ${line.total().format()}",
                )
            }
            appendLine("Subtotal ${subtotal().format()}")
            appendLine("Tax $taxPercent% ${tax().format()}")
            appendLine("Total ${total().format()}")
        }
}

/** Deterministic invoice numbering: VS-2026-000123 per account sequence. */
object InvoiceNumbering {
    fun format(
        year: Int,
        sequence: Int,
    ): String {
        require(sequence >= 1) { "sequence starts at 1" }
        return "VS-$year-" + sequence.toString().padStart(6, '0')
    }

    fun parse(number: String): Pair<Int, Int>? {
        val parts = number.split('-')
        if (parts.size != 3 || parts[0] != "VS") return null
        val year = parts[1].toIntOrNull() ?: return null
        val sequence = parts[2].toIntOrNull() ?: return null
        return year to sequence
    }
}

/**
 * Dunning ladder: what to do with an account whose payment failed, as a pure
 * function of days past due. Grace first, then read-only, then suspension.
 */
object DunningPolicy {
    enum class Stage { NONE, REMINDER, RETRY, READ_ONLY, SUSPEND, DELETE_ELIGIBLE }

    fun stageFor(daysPastDue: Long): Stage =
        when {
            daysPastDue <= 0 -> Stage.NONE
            daysPastDue <= 3 -> Stage.REMINDER
            daysPastDue <= 7 -> Stage.RETRY
            daysPastDue <= 14 -> Stage.READ_ONLY
            daysPastDue <= 30 -> Stage.SUSPEND
            else -> Stage.DELETE_ELIGIBLE
        }

    fun accountStatusFor(
        stage: Stage,
        current: AccountStatus,
    ): AccountStatus =
        when (stage) {
            Stage.NONE -> if (current == AccountStatus.PAST_DUE) AccountStatus.ACTIVE else current
            Stage.REMINDER, Stage.RETRY, Stage.READ_ONLY -> AccountStatus.PAST_DUE
            Stage.SUSPEND, Stage.DELETE_ELIGIBLE -> AccountStatus.SUSPENDED
        }

    fun canRender(stage: Stage): Boolean = stage == Stage.NONE || stage == Stage.REMINDER || stage == Stage.RETRY

    fun nextActionAt(
        dueAtEpochSec: Long,
        stage: Stage,
    ): Long? {
        val offsetDays =
            when (stage) {
                Stage.NONE -> 1L
                Stage.REMINDER -> 4L
                Stage.RETRY -> 8L
                Stage.READ_ONLY -> 15L
                Stage.SUSPEND -> 31L
                Stage.DELETE_ELIGIBLE -> return null
            }
        return dueAtEpochSec + offsetDays * 86_400L
    }
}

object BillingMath {
    /** Trial conversion and churn helpers over plain counts. */
    fun conversionRate(
        started: Int,
        converted: Int,
    ): Double {
        require(started >= 0 && converted in 0..maxOf(started, 0)) { "invalid counts" }
        return if (started == 0) 0.0 else converted.toDouble() / started
    }

    fun monthlyRecurringRevenue(subscriptions: List<Subscription>): Money {
        var total = 0L
        for (sub in subscriptions) {
            if (sub.status == SubscriptionStatus.ACTIVE ||
                sub.status == SubscriptionStatus.PAST_DUE
            ) {
                val monthly =
                    if (sub.cycle == BillingCycle.ANNUAL) {
                        sub.totalPeriodPrice().minorUnits / 12
                    } else {
                        sub.totalPeriodPrice().minorUnits
                    }
                total += monthly
            }
        }
        return Money(total, "USD")
    }

    fun annualRecurringRevenue(subscriptions: List<Subscription>): Money = monthlyRecurringRevenue(subscriptions).times(12)

    /** Revenue per account grouped by tier, for plan-mix reporting. */
    fun revenueByTier(subscriptions: List<Subscription>): Map<PlanTier, Money> =
        subscriptions
            .filter { it.status == SubscriptionStatus.ACTIVE }
            .groupBy { it.planTier }
            .mapValues { (_, subs) -> monthlyRecurringRevenue(subs) }
}
