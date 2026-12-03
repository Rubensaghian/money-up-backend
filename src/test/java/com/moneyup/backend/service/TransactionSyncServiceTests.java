package com.moneyup.backend.service;

import com.moneyup.backend.Accounts;
import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.AccountsRepository;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.moneyup.backend.Repository.TransactionRepository;
import com.plaid.client.model.*;
import com.plaid.client.request.PlaidApi;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import retrofit2.Response;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TransactionSyncServiceTests {
    private final PlaidApi api = mock(PlaidApi.class, Answers.RETURNS_DEEP_STUBS);
    private final AccountsRepository accounts = mock(AccountsRepository.class);
    private final TransactionSaveService save = mock(TransactionSaveService.class);
    private final AccountSnapshotService snapshots = mock(AccountSnapshotService.class);
    private final PlaidConnectionRepository connections = mock(PlaidConnectionRepository.class);
    private final TransactionSyncService service = new TransactionSyncService(api,
            connections, mock(TextEncryptor.class), mock(TransactionRepository.class),
            accounts, save, mock(BudgetAlertService.class), snapshots);
    private final PlaidConnection connection = new PlaidConnection();
    private final AccountsGetResponse snapshot = new AccountsGetResponse();

    private void plaidReturns(TransactionsSyncResponse page) throws IOException {
        connection.setId(UUID.randomUUID());
        connection.setUserId(UUID.randomUUID());
        connection.setAccessTokenEncrypted("encrypted");
        when(api.transactionsSync(any()).execute()).thenReturn(Response.success(page.nextCursor("next").hasMore(false)));
        when(api.accountsGet(any()).execute()).thenReturn(Response.success(snapshot));
    }

    private static TransactionsSyncResponse added() {
        return new TransactionsSyncResponse().added(List.of(
                new com.plaid.client.model.Transaction().accountId("new").transactionId("t1").amount(1.0)));
    }

    @Test
    void unknownAccountIsFetchedAndTheSyncCarriesOn() throws IOException {
        plaidReturns(added());
        when(accounts.findByPlaidAccountIdAndPlaidConnectionId(eq("new"), any()))
                .thenReturn(Optional.empty(), Optional.of(new Accounts()));

        service.syncTransactions(connection);

        verify(snapshots).saveSnapshot(connection.getId(), connection.getUserId(), snapshot);
        verify(save).saveTransaction(argThat(list -> list.size() == 1), eq(List.of()), eq("next"), eq(connection));
    }

    @Test
    void accountStillUnknownAfterRefreshFailsWithoutSaving() throws IOException {
        plaidReturns(added());
        when(accounts.findByPlaidAccountIdAndPlaidConnectionId(eq("new"), any())).thenReturn(Optional.empty());

        assertThrows(IOException.class, () -> service.syncTransactions(connection));
        verifyNoInteractions(save);
        verify(connections).setTransactionsFailedAt(eq(connection.getId()), any());
    }

    @Test
    void removalForAnUnknownAccountIsSkipped() throws IOException {
        plaidReturns(new TransactionsSyncResponse().removed(List.of(
                new RemovedTransaction().accountId("gone").transactionId("t1"))));
        when(accounts.findByPlaidAccountIdAndPlaidConnectionId(eq("gone"), any())).thenReturn(Optional.empty());

        service.syncTransactions(connection);

        verify(save).saveTransaction(List.of(), List.of(), "next", connection);
        verifyNoInteractions(snapshots);
    }
}
