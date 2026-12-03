package com.moneyup.backend.controller;

import com.moneyup.backend.service.MfaService;
import com.moneyup.backend.service.PlaidService;
import com.moneyup.backend.dto.ConnectionSetupResponse;
import com.moneyup.backend.dto.PlaidConnectionResponse;
import com.moneyup.backend.dto.PublicTokenRequest;

import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class PlaidController {

   private final PlaidService plaidService;

    private final MfaService mfaService;

    public PlaidController(PlaidService plaidService, MfaService mfaService) {
       this.plaidService = plaidService;
       this.mfaService = mfaService;
    }

    @PostMapping("/generate_link_token")
    public Map<String,String> generateLinkToken(Authentication authentication) throws IOException {
        String username = authentication.getName();

        requireMfa(username);
        String linkToken = plaidService.createLinkToken(username);

        return Map.of("link_token", linkToken);
    }

    @PostMapping("/swap_public_token")
    public ConnectionSetupResponse swapPublicToken(
            @Valid @RequestBody PublicTokenRequest request, Authentication authentication) throws IOException {

        String username = authentication.getName();

        requireMfa(username);
        String publicToken = request.publicToken();
        return plaidService.swapPublicToken(publicToken, username);
    }

    @PostMapping("/api/connections/{id}/link_token")
    public Map<String, String> reconnectLinkToken(@PathVariable UUID id, Authentication authentication) throws IOException {
        requireMfa(authentication.getName());
        return Map.of("link_token", plaidService.createUpdateLinkToken(authentication.getName(), id));
    }

    @PostMapping("/api/connections/{id}/reconnected")
    public ConnectionSetupResponse reconnected(@PathVariable UUID id, Authentication authentication) throws IOException {
        requireMfa(authentication.getName());
        return plaidService.completeReconnect(authentication.getName(), id);
    }

    // Plaid requires MFA wherever Link runs. 428 lets the frontend point the user to the setup.
    private void requireMfa(String username) {
        if (!mfaService.isEnabled(username)) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED,
                    "Turn on two-step verification on your Profile page before connecting a bank.");
        }
    }

    @GetMapping("/api/accounts")
    public ResponseEntity<List<PlaidConnectionResponse>> getAccounts(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(plaidService.getAccounts(authentication.getName()));
    }

    @GetMapping("/api/data-version")
    public ResponseEntity<Map<String, String>> getDataVersion(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("version", plaidService.getDataVersion(authentication.getName())));
    }
}
