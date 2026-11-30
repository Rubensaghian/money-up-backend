package com.moneyup.backend.service;

import com.moneyup.backend.*;
import com.moneyup.backend.Repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BudgetAlertServiceTests {
    private jakarta.persistence.EntityManager em = mock(jakarta.persistence.EntityManager.class);
    private BudgetService budgetService;
    private org.springframework.context.ApplicationEventPublisher notifications;
    private BudgetAlertService service;
    private User user;
    private Budget budget;
    private Transaction added;
    private final LocalDate periodStart = LocalDate.of(2026, 11, 1);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-14T12:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setup() {
        BudgetRepository budgets = mock(BudgetRepository.class);
        UserRepository users = mock(UserRepository.class);
        AccountsRepository accounts = mock(AccountsRepository.class);
        budgetService = mock(BudgetService.class);
        notifications = mock(org.springframework.context.ApplicationEventPublisher.class);
        service = new BudgetAlertService(budgets, users, accounts, budgetService, notifications, clock, em);
        user = new User();
        user.setId(UUID.randomUUID());
        budget = new Budget();
        budget.setUserId(user.getId());
        budget.setName("Food <b>");
        budget.setAmount(new BigDecimal("100"));
        budget.setCurrencyCode("USD");
        UUID accountId = UUID.randomUUID();
        budget.getAccountIds().add(accountId);
        added = new Transaction();
        added.setAccountId(accountId);
        added.setAmount(new BigDecimal("5"));
        added.setPending(false);
        added.setIsoCurrencyCode("USD");
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(budgets.findAllByAccountIds(any())).thenReturn(List.of(budget));
    }

    private void spent(String spent) {
        BigDecimal s = new BigDecimal(spent);
        when(budgetService.spend(any(), any())).thenReturn(new BudgetService.Spend(s,
                s.multiply(BigDecimal.valueOf(100)).divide(budget.getAmount(), 2, java.math.RoundingMode.DOWN),
                new BudgetService.Period(periodStart, periodStart.plusMonths(1)), List.of(), 0));
    }

    private void run() { service.onTransactionsSaved(List.of(added)); }

    private void expectSent(int times) {
        verify(notifications, times(times)).publishEvent(any(NotificationService.Alert.class));
    }

    @Test void locksBudgetRowBeforeEvaluating() {
        spent("90"); run();
        verify(em).refresh(budget, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    }

    @Test void belowThresholdSendsNothing() { spent("89"); run(); expectSent(0); }

    @Test void crossingThresholdSendsOnceAndEscapesName() {
        spent("90");
        run();
        verify(notifications).publishEvent(argThat((NotificationService.Alert a) -> a.userId().equals(user.getId()) && a.body().contains("Food &lt;b&gt;")));
        run();
        expectSent(1); // thresholdSent now true and not over
    }

    @Test void customThresholdIsHonored() { user.setAlertThresholdPercent(50); spent("50"); run(); expectSent(1); }

    @Test void disabledUserGetsNothing() { user.setNotificationsEnabled(false); spent("120"); run(); expectSent(0); }

    @Test void batchCrossingBothSendsOneMessage() { spent("150"); run(); expectSent(1); }

    @Test void everyTransactionSendsWhileOver() { spent("90"); run(); spent("120"); run(); spent("130"); run(); expectSent(3); }

    @Test void onceSendsThresholdThenFirstOverThenNothingUntilNextPeriod() {
        user.setNotificationFrequency(NotificationFrequency.ONCE);
        spent("90"); run(); spent("120"); run(); spent("130"); run(); expectSent(2);
        budget.setAlertPeriodStart(periodStart.minusMonths(1)); // new period resets
        spent("95"); run(); expectSent(3);
    }

    @Test void onceWithBatchCrossingBothSendsOnlyOneThenNoMore() {
        user.setNotificationFrequency(NotificationFrequency.ONCE);
        spent("150"); run(); spent("160"); run(); expectSent(1);
    }

    @Test void dailyDigestCapsPerDayAndResumesNextDay() {
        user.setNotificationFrequency(NotificationFrequency.DAILY_DIGEST);
        spent("90"); run();
        spent("120"); run();           // over, first over alert today
        spent("130"); run();           // capped
        expectSent(2);
        budget.setLastOverAlertAt(Instant.parse("2026-11-13T23:00:00Z"));
        spent("140"); run();
        expectSent(3);
    }

    @Test void periodChangeResetsState() {
        budget.setAlertPeriodStart(periodStart.minusMonths(1));
        budget.setAlertThresholdSent(true);
        budget.setLastOverAlertAt(Instant.parse("2026-10-20T00:00:00Z"));
        spent("95"); run();
        expectSent(1);
    }

    @Test void nonCountingTransactionDoesNotEvaluate() {
        added.setPending(true);
        spent("95"); run();
        expectSent(0);
    }
}
