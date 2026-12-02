package com.stog.backend;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class AccountController {
    private final AuthService service;
    private final AccountDeletionService deletion;

    AccountController(AuthService service, AccountDeletionService deletion) {
        this.service = service;
        this.deletion = deletion;
    }

    @GetMapping("/api/me/account")
    ResponseEntity<AccountResponse> account(Authentication authentication) {
        AuthService.AccountStatus status = service.account(ProfileController.principal(authentication));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new AccountResponse(status.hasPassword(),
            status.providers(), status.requiredTermsVersion(), status.agreedTermsVersion()));
    }

    @PutMapping("/api/me/identities/{provider}")
    ResponseEntity<Void> link(@PathVariable String provider, @Valid @RequestBody LinkRequest request, Authentication authentication) {
        service.link(ProfileController.principal(authentication), provider, request.providerToken());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/api/me/identities/{provider}")
    ResponseEntity<Void> unlink(@PathVariable String provider, Authentication authentication) {
        service.unlink(ProfileController.principal(authentication), provider);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/api/me/terms")
    ResponseEntity<Void> agree(@Valid @RequestBody TermsRequest request, Authentication authentication) {
        service.agreeTerms(ProfileController.principal(authentication), request.version());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/api/me")
    ResponseEntity<Void> deleteAccount(Authentication authentication) {
        deletion.delete(ProfileController.principal(authentication));
        return ResponseEntity.noContent().build();
    }

    record AccountResponse(@JsonProperty("has_password") boolean hasPassword, List<String> providers,
        @JsonProperty("required_terms_version") String requiredTermsVersion,
        @JsonProperty("agreed_terms_version") String agreedTermsVersion) {}

    record LinkRequest(
        @JsonProperty("provider_token") @NotBlank @Size(max = 4096) @Pattern(regexp = "\\S+") String providerToken) {}

    record TermsRequest(@NotBlank @Size(max = 16) String version) {}
}
