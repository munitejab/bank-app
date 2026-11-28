package com.bank.app.admin;

import com.bank.app.admin.AdminDtos.AdminTransfer;
import com.bank.app.admin.AdminDtos.AuditRow;
import com.bank.app.admin.AdminDtos.Overview;
import com.bank.app.admin.AdminDtos.Reconciliation;
import com.bank.app.audit.AuditAction;
import com.bank.app.audit.AuditService;
import com.bank.app.audit.AuditService.Entry;
import com.bank.app.common.ApiException;
import com.bank.app.money.PageDto;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin console API. Strictly READ-ONLY: nothing here can move money or change a transfer, so a
 * compromised or mistaken admin session cannot damage balances. Access is enforced in SecurityConfig
 * (/api/admin/** requires ROLE_ADMIN, resolved from the database on every request).
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminOverviewService overview;
    private final AdminReconciliationService reconciliation;
    private final AdminTransferService transfers;
    private final AuditQueryService auditQuery;
    private final AuditService audit;

    public AdminController(AdminOverviewService overview, AdminReconciliationService reconciliation,
                           AdminTransferService transfers, AuditQueryService auditQuery, AuditService audit) {
        this.overview = overview;
        this.reconciliation = reconciliation;
        this.transfers = transfers;
        this.auditQuery = auditQuery;
        this.audit = audit;
    }

    /** Polled by the dashboard, so it is deliberately not audited. */
    @GetMapping("/overview")
    public Overview overview() {
        return overview.snapshot();
    }

    @GetMapping("/reconciliation")
    public Reconciliation reconciliation(@AuthenticationPrincipal UUID adminId) {
        Reconciliation r = reconciliation.run();
        audit.recordIndependent(Entry.ok(AuditAction.ADMIN_VIEW, adminId, null, "REPORT", null,
                "Reconciliation run: " + (r.allClear() ? "all clear" : "DISCREPANCIES FOUND")));
        return r;
    }

    @GetMapping("/transfers/attention")
    public List<AdminTransfer> attention() {
        return transfers.needingAttention();
    }

    @GetMapping("/transfers")
    public PageDto<AdminTransfer> transfers(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String mode,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "25") int size) {
        return transfers.list(status, mode, page, size);
    }

    @GetMapping("/audit")
    public PageDto<AuditRow> audit(@AuthenticationPrincipal UUID adminId,
                                   @RequestParam(required = false) String action,
                                   @RequestParam(required = false) String outcome,
                                   @RequestParam(required = false) String actor,
                                   @RequestParam(required = false) String since,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "50") int size) {
        Instant sinceInstant = null;
        if (since != null && !since.isBlank()) {
            try {
                sinceInstant = Instant.parse(since.trim());
            } catch (DateTimeParseException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "since must be an ISO-8601 instant");
            }
        }
        PageDto<AuditRow> result = auditQuery.search(action, outcome, actor, sinceInstant, page, size);
        if (page == 0) { // opening / re-filtering the log is an access worth recording; paging through it is not
            audit.recordIndependent(Entry.ok(AuditAction.ADMIN_VIEW, adminId, null, "REPORT", null, "Audit log viewed"));
        }
        return result;
    }
}
