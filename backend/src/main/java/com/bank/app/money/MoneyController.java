package com.bank.app.money;

import com.bank.app.account.AccountDto;
import com.bank.app.account.AccountService;
import com.bank.app.audit.AuditAction;
import com.bank.app.audit.AuditService;
import com.bank.app.audit.AuditService.Entry;
import com.bank.app.common.ApiException;
import com.bank.app.common.Failures;
import com.bank.app.ledger.TxnDto;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferResult;
import com.bank.app.transfer.TransferStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class MoneyController {

    public record AmountRequest(
            @NotNull @DecimalMin(value = "0.01", message = "must be at least 0.01")
            @Digits(integer = 15, fraction = 2, message = "max 2 decimal places") BigDecimal amount,
            @Size(max = 200) String description) {}

    public record TransferRequest(
            @NotNull UUID fromAccountId,
            @NotBlank @Size(max = 20) String toAccountNumber,
            @NotNull @DecimalMin(value = "0.01", message = "must be at least 0.01")
            @Digits(integer = 15, fraction = 2, message = "max 2 decimal places") BigDecimal amount,
            @Size(max = 200) String description,
            /** IMPS (instant, default) or NEFT (queued for the next batch window). */
            TransferMode mode) {}

    private final MoneyService money;
    private final AccountService accounts;
    private final AuditService audit;

    public MoneyController(MoneyService money, AccountService accounts, AuditService audit) {
        this.money = money;
        this.accounts = accounts;
        this.audit = audit;
    }

    /**
     * Money requests that are refused or fail leave no trace in their own (rolled back) transaction, so the
     * rejection is audited here, outside it. Successes are audited inside the transaction by MoneyService.
     */
    private <T> T audited(String operation, UUID userId, Supplier<T> action) {
        try {
            return action.get();
        } catch (ApiException e) {
            audit.recordIndependent(Entry.failed(AuditAction.MONEY_REJECTED, userId, null, "REQUEST", null,
                    operation + " rejected: " + e.getCode()));
            throw e;
        } catch (RuntimeException e) {
            audit.recordIndependent(Entry.failed(AuditAction.MONEY_REJECTED, userId, null, "REQUEST", null,
                    operation + " failed: " + (Failures.isTransient(e) ? "SERVICE_BUSY" : "INTERNAL_ERROR")));
            throw e;
        }
    }

    @GetMapping("/accounts/me")
    public AccountDto me(@AuthenticationPrincipal UUID userId) {
        return accounts.getByUser(userId);
    }

    @PostMapping("/accounts/{id}/deposit")
    public TxnDto deposit(@AuthenticationPrincipal UUID userId, @PathVariable UUID id,
                          @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody AmountRequest req) {
        return audited("Deposit", userId, () -> money.deposit(userId, id, req.amount(), req.description(), key));
    }

    @PostMapping("/accounts/{id}/withdraw")
    public TxnDto withdraw(@AuthenticationPrincipal UUID userId, @PathVariable UUID id,
                           @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody AmountRequest req) {
        return audited("Withdrawal", userId, () -> money.withdraw(userId, id, req.amount(), req.description(), key));
    }

    @PostMapping("/transfers")
    public ResponseEntity<TransferResult> transfer(@AuthenticationPrincipal UUID userId,
                                                   @RequestHeader("Idempotency-Key") String key,
                                                   @Valid @RequestBody TransferRequest req) {
        TransferMode mode = req.mode() == null ? TransferMode.IMPS : req.mode();
        TransferResult result = audited(mode + " transfer", userId, () -> money.transfer(userId, req.fromAccountId(),
                req.toAccountNumber(), req.amount(), req.description(), key, mode));
        // 202 Accepted: a NEFT transfer is queued, not yet completed. Replays of the same key answer identically.
        boolean queued = TransferStatus.PENDING.name().equals(result.status());
        return ResponseEntity.status(queued ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result);
    }

    @GetMapping("/accounts/{id}/transactions")
    public PageDto<TxnDto> transactions(@AuthenticationPrincipal UUID userId, @PathVariable UUID id,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        return money.history(userId, id, page, size);
    }
}
