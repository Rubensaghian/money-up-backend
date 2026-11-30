package com.moneyup.backend.service;

import com.moneyup.backend.*;
import com.moneyup.backend.Repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class BudgetAlertService {
    private final BudgetRepository budgets;
    private final UserRepository users;
    private final AccountsRepository accounts;
    private final BudgetService budgetService;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final EntityManager em;

    public BudgetAlertService(BudgetRepository budgets, UserRepository users, AccountsRepository accounts,
                              BudgetService budgetService, ApplicationEventPublisher events, Clock clock,
                              EntityManager em) {
        this.budgets = budgets;
        this.users = users;
        this.accounts = accounts;
        this.budgetService = budgetService;
        this.events = events;
        this.clock = clock;
        this.em = em;
    }

    /** Call after newly ADDED transactions are committed. */
    @Transactional
    public void onTransactionsSaved(Collection<Transaction> added) {
        Set<UUID> accountIds = added.stream().map(Transaction::getAccountId).collect(Collectors.toSet());
        if (accountIds.isEmpty()) return;
        for (Budget budget : budgets.findAllByAccountIds(accountIds)) {
            if (added.stream().anyMatch(t -> counts(budget, t))) evaluate(budget);
        }
    }

    // Mirrors BudgetService's COUNTED rule; new transactions cannot be excluded yet.
    private boolean counts(Budget budget, Transaction t) {
        String currency = t.getIsoCurrencyCode() != null ? t.getIsoCurrencyCode() : t.getUnofficialCurrencyCode();
        return budget.getAccountIds().contains(t.getAccountId()) && !Boolean.TRUE.equals(t.getPending())
                && t.getAmount() != null && t.getAmount().signum() > 0 && budget.getCurrencyCode().equals(currency);
    }

    private void evaluate(Budget budget) {
        // Row lock until commit serializes overlapping syncs; refresh so we see the other sync's alert state.
        em.refresh(budget, LockModeType.PESSIMISTIC_WRITE);
        User user = users.findById(budget.getUserId()).orElse(null);
        if (user == null || !user.isNotificationsEnabled()) return;
        BudgetService.Spend spend = budgetService.spend(budget, accounts.findAllById(budget.getAccountIds()));
        LocalDate periodStart = spend.period().start();
        if (!periodStart.equals(budget.getAlertPeriodStart())) {
            budget.setAlertPeriodStart(periodStart);
            budget.setAlertThresholdSent(false);
            budget.setLastOverAlertAt(null);
        }
        boolean over = spend.spent().compareTo(budget.getAmount()) > 0;
        Instant now = clock.instant();
        boolean send;
        if (!budget.isAlertThresholdSent()) {
            send = spend.percent().compareTo(java.math.BigDecimal.valueOf(user.getAlertThresholdPercent())) >= 0;
            budget.setAlertThresholdSent(send);
        } else if (!over) {
            send = false;
        } else {
            send = switch (user.getNotificationFrequency()) {
                case EVERY_TRANSACTION -> true;
                case ONCE -> budget.getLastOverAlertAt() == null;
                case DAILY_DIGEST -> budget.getLastOverAlertAt() == null
                        || !budget.getLastOverAlertAt().atZone(clock.getZone()).toLocalDate()
                        .equals(now.atZone(clock.getZone()).toLocalDate());
            };
        }
        if (!send) return;
        if (over) budget.setLastOverAlertAt(now);
        budgets.save(budget);
        String name = HtmlUtils.htmlEscape(budget.getName());
        String currency = HtmlUtils.htmlEscape(budget.getCurrencyCode());
        events.publishEvent(new NotificationService.Alert(user.getId(), "Budget alert: " + budget.getName().replaceAll("[\\r\\n]+", " "),
                "<p>Your budget <b>" + name + "</b> is at " + spend.percent().stripTrailingZeros().toPlainString() + "%"
                        + (over ? " (over budget)" : "") + ".</p><p>Spent " + spend.spent().toPlainString() + " of "
                        + budget.getAmount().toPlainString() + " " + currency + ".</p>"));
    }
}
