package com.moneyup.backend.service;

import com.moneyup.backend.Accounts;
import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.AccountsRepository;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.moneyup.backend.Repository.TransactionRepository;
import com.plaid.client.model.AccountsGetRequest;
import com.plaid.client.model.AccountsGetResponse;
import com.plaid.client.model.RemovedTransaction;
import com.plaid.client.model.Transaction;
import com.plaid.client.model.TransactionsSyncRequest;
import com.plaid.client.model.TransactionsSyncResponse;
import com.plaid.client.request.PlaidApi;
import lombok.NonNull;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import retrofit2.Response;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class TransactionSyncService {
    private static final Logger log = LoggerFactory.getLogger(TransactionSyncService.class);

    private final PlaidApi plaidClient;
    private final TextEncryptor tokenEncryptor;
    private final TransactionRepository transactionRepository;
    private final AccountsRepository accountsRepository;
    private final TransactionSaveService transactionSaveService;
    private final BudgetAlertService budgetAlertService;
    private final PlaidConnectionRepository plaidConnectionRepository;
    private final AccountSnapshotService accountSnapshotService;

    public TransactionSyncService(PlaidApi plaidClient,
                                  PlaidConnectionRepository plaidConnectionRepository,
                                  TextEncryptor tokenEncryptor,
                                  TransactionRepository transactionRepository,
                                  AccountsRepository accountsRepository, TransactionSaveService transactionSaveService,
                                  BudgetAlertService budgetAlertService,
                                  AccountSnapshotService accountSnapshotService) {
        this.plaidClient = plaidClient;
        this.tokenEncryptor = tokenEncryptor;
        this.transactionRepository = transactionRepository;
        this.accountsRepository = accountsRepository;
        this.transactionSaveService = transactionSaveService;
        this.budgetAlertService = budgetAlertService;
        this.accountSnapshotService = accountSnapshotService;
        this.plaidConnectionRepository = plaidConnectionRepository;
    }

    public void syncTransactions(PlaidConnection connection) throws IOException {
        try {
            runSync(connection);
        } catch (IOException | RuntimeException e) {
            plaidConnectionRepository.setTransactionsFailedAt(connection.getId(), Instant.now());
            throw e;
        }
    }

    private void runSync(PlaidConnection connection) throws IOException {

        String cursor = connection.getCursor();
        String accessTokenEncrypted = connection.getAccessTokenEncrypted();

        TransactionsSyncRequest request = new TransactionsSyncRequest()
                .accessToken(tokenEncryptor.decrypt(accessTokenEncrypted));

        if (cursor != null && !cursor.isEmpty()) {
            request.setCursor(cursor);
        }

        Response<TransactionsSyncResponse> response = plaidClient.transactionsSync(request).execute();
        TransactionsSyncResponse body = response.body();

        List<com.moneyup.backend.Transaction> transactionsToUpdate = new ArrayList<>();
        List<com.moneyup.backend.Transaction> transactionsToDelete = new ArrayList<>();
        List<com.moneyup.backend.Transaction> newTransactions = new ArrayList<>();

        if (!response.isSuccessful() || body == null) {
            throw syncFailure(connection, response);
        }

        handleUpdateTransactions(body.getAdded(), connection, transactionsToUpdate, newTransactions);
        handleUpdateTransactions(body.getModified(), connection, transactionsToUpdate, null);
        handleDeletedTransactions(body.getRemoved(), connection, transactionsToDelete);

        while (body.getHasMore()) {
            request.setCursor(body.getNextCursor());

            response = plaidClient.transactionsSync(request).execute();
            body = response.body();

            if (!response.isSuccessful() || body == null) {
                throw syncFailure(connection, response);
            }

            handleUpdateTransactions(body.getAdded(), connection, transactionsToUpdate, newTransactions);
            handleUpdateTransactions(body.getModified(), connection, transactionsToUpdate, null);
            handleDeletedTransactions(body.getRemoved(), connection, transactionsToDelete);
        }

        transactionSaveService.saveTransaction(
                transactionsToUpdate, transactionsToDelete, body.getNextCursor(), connection);

        try {
            budgetAlertService.onTransactionsSaved(newTransactions);
        } catch (Exception e) {
            log.error("Budget alert evaluation failed", e); // never break sync
        }
    }

    private void handleUpdateTransactions(@NonNull List<Transaction> update, PlaidConnection connection,
                                         List<com.moneyup.backend.Transaction> transactionsToUpdate,
                                         List<com.moneyup.backend.Transaction> newTransactions) throws IOException {
        if (update.isEmpty()) return;

        for (Transaction transaction : update) {
            String plaidAccountId = transaction.getAccountId();
            Optional<Accounts> saved = findAccount(plaidAccountId, connection);
            if (saved.isEmpty()) { // opened since the last account refresh
                refreshAccounts(connection);
                saved = findAccount(plaidAccountId, connection);
            }
            Accounts accounts = saved.orElseThrow(() -> new IOException("Plaid account not found: " + plaidAccountId));
            UUID accountId = accounts.getId();
            String plaidTransactionId = transaction.getTransactionId();

            Optional<com.moneyup.backend.Transaction> existing =
                    transactionRepository.findByAccountIdAndPlaidTransactionId(accountId, plaidTransactionId);
            com.moneyup.backend.Transaction transactionToChange = existing.orElseGet(com.moneyup.backend.Transaction::new);
            if (existing.isEmpty() && newTransactions != null) newTransactions.add(transactionToChange);

            transactionToChange.setAccountId(accountId);
            transactionToChange.setPlaidTransactionId(plaidTransactionId);
            transactionToChange.setAmount(decimal(transaction.getAmount()));
            transactionToChange.setIsoCurrencyCode(transaction.getIsoCurrencyCode());
            transactionToChange.setUnofficialCurrencyCode(transaction.getUnofficialCurrencyCode());
            transactionToChange.setDatetime(transaction.getDatetime() == null ? null : transaction.getDatetime().toInstant());
            transactionToChange.setDate(transaction.getDate());
            transactionToChange.setPending(transaction.getPending());
            transactionToChange.setPendingTransactionId(transaction.getPendingTransactionId());
            transactionToChange.setMerchantName(transaction.getMerchantName());

            transactionsToUpdate.add(transactionToChange);
        }
    }

    private void handleDeletedTransactions(@NonNull List<RemovedTransaction> deleted, PlaidConnection connection,
                                          List<com.moneyup.backend.Transaction> transactionsToDelete) throws IOException {
        if (deleted.isEmpty()) return;

        for (RemovedTransaction transaction : deleted) {
            String plaidAccountId = transaction.getAccountId();

            Optional<Accounts> accounts = findAccount(plaidAccountId, connection);
            if (accounts.isEmpty()) continue; // never saved the account, so there is nothing to delete
            UUID accountId = accounts.get().getId();

            String plaidTransactionId = transaction.getTransactionId();

            Optional<com.moneyup.backend.Transaction> transactionToDelete =
                    transactionRepository.findByAccountIdAndPlaidTransactionId(accountId, plaidTransactionId);

            if (transactionToDelete.isEmpty()) {
                continue;
            }

            transactionsToDelete.add(transactionToDelete.get());
        }
    }

    private IOException syncFailure(PlaidConnection connection, Response<?> response) throws IOException {
        String code = PlaidErrors.code(response);
        if ("ITEM_LOGIN_REQUIRED".equals(code)) {
            plaidConnectionRepository.setErrorCode(connection.getId(), code);
        }
        return new IOException("Plaid transactions sync request failed with status: " + response.code() + " " + code);
    }

    private Optional<Accounts> findAccount(String plaidAccountId, PlaidConnection connection) {
        return accountsRepository.findByPlaidAccountIdAndPlaidConnectionId(plaidAccountId, connection.getId());
    }

    private void refreshAccounts(PlaidConnection connection) throws IOException {
        Response<AccountsGetResponse> response = plaidClient.accountsGet(new AccountsGetRequest()
                .accessToken(tokenEncryptor.decrypt(connection.getAccessTokenEncrypted()))).execute();
        AccountsGetResponse body = response.body();
        if (!response.isSuccessful() || body == null) {
            throw new IOException("Plaid account request failed with status: " + response.code());
        }
        accountSnapshotService.saveSnapshot(connection.getId(), connection.getUserId(), body);
    }

    private static BigDecimal decimal(Double value) {
        return value == null ? null : BigDecimal.valueOf(value);
    }
}
