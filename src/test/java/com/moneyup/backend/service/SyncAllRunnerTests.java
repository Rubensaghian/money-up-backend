package com.moneyup.backend.service;

import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.plaid.client.model.ItemWebhookUpdateRequest;
import com.plaid.client.model.ItemWebhookUpdateResponse;
import com.plaid.client.request.PlaidApi;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import retrofit2.Call;
import retrofit2.Response;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SyncAllRunnerTests {
    private final PlaidConnectionRepository repo = mock(PlaidConnectionRepository.class);
    private final TransactionSyncService sync = mock(TransactionSyncService.class);
    private final PlaidApi api = mock(PlaidApi.class);
    private final TextEncryptor enc = Encryptors.delux("test-secret-used-only-for-unit-tests", "0011223344556677");
    private final SyncAllRunner runner =
            new SyncAllRunner(repo, sync, api, enc, mock(ConfigurableApplicationContext.class), "https://example.test/hook");

    private PlaidConnection conn() {
        PlaidConnection c = new PlaidConnection();
        c.setId(UUID.randomUUID());
        c.setAccessTokenEncrypted(enc.encrypt("access-test"));
        return c;
    }

    @SuppressWarnings("unchecked")
    private void webhookOk() throws IOException {
        Call<ItemWebhookUpdateResponse> call = mock(Call.class);
        when(call.execute()).thenReturn(Response.success(new ItemWebhookUpdateResponse()));
        when(api.itemWebhookUpdate(any())).thenReturn(call);
    }

    @Test
    void failureOnOneConnectionDoesNotStopOthersAndExitCodeIsOne() throws Exception {
        PlaidConnection bad = conn(), good = conn();
        when(repo.findAll()).thenReturn(List.of(bad, good));
        webhookOk();
        doThrow(new IOException("boom")).when(sync).syncTransactions(bad);

        assertEquals(1, runner.syncAll());
        verify(sync).syncTransactions(good);
        var sent = org.mockito.ArgumentCaptor.forClass(ItemWebhookUpdateRequest.class);
        verify(api, times(2)).itemWebhookUpdate(sent.capture());
        assertEquals("https://example.test/hook", sent.getValue().getWebhook());
    }

    @Test
    void allSuccessfulExitsZero() throws Exception {
        when(repo.findAll()).thenReturn(List.of(conn(), conn()));
        webhookOk();
        assertEquals(0, runner.syncAll());
        verify(sync, times(2)).syncTransactions(any());
    }

    @Test
    void runnerBeanExistsOnlyWhenFlagIsSet() {
        var base = new ApplicationContextRunner().withUserConfiguration(SyncAllRunner.class)
                .withBean(PlaidConnectionRepository.class, () -> repo).withBean(TransactionSyncService.class, () -> sync)
                .withBean(PlaidApi.class, () -> api).withBean(TextEncryptor.class, () -> enc)
                .withPropertyValues("plaid.webhook=https://example.test/hook");
        base.run(ctx -> assertFalse(ctx.containsBean("syncAllRunner")));
        // flag on: bean is created (not run via ApplicationRunner here, so nothing exits)
        base.withPropertyValues("moneyup.sync-all=true").run(ctx -> assertTrue(ctx.containsBean("syncAllRunner")));
        verifyNoInteractions(sync);
    }
}
