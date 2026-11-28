package com.bank.app.admin;

import com.bank.app.account.AccountService;
import com.bank.app.audit.AuditAction;
import com.bank.app.audit.AuditService;
import com.bank.app.audit.AuditService.Entry;
import com.bank.app.user.User;
import com.bank.app.user.UserRepository;
import java.util.Locale;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the first admin from configuration. Rules chosen to be safe against account squatting:
 *  - it only CREATES a new user; an existing ordinary user with that email is NEVER promoted (someone could
 *    have registered the address before the real admin did);
 *  - the password must be at least 12 characters;
 *  - the password is hashed immediately and never logged or audited.
 */
@Service
public class AdminBootstrapService {

    public enum Result { CREATED, ALREADY_ADMIN, EXISTING_USER_NOT_PROMOTED, REJECTED }

    static final int MIN_PASSWORD_LENGTH = 12;

    private final UserRepository users;
    private final AccountService accounts;
    private final PasswordEncoder encoder;
    private final AuditService audit;

    public AdminBootstrapService(UserRepository users, AccountService accounts, PasswordEncoder encoder,
                                 AuditService audit) {
        this.users = users;
        this.accounts = accounts;
        this.encoder = encoder;
        this.audit = audit;
    }

    @Transactional
    public Result ensureAdmin(String rawEmail, String password) {
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (!email.contains("@") || password == null || password.length() < MIN_PASSWORD_LENGTH
                || password.length() > 72) {
            return Result.REJECTED;
        }
        Optional<User> existing = users.findByEmail(email);
        if (existing.isPresent()) {
            return existing.get().isAdmin() ? Result.ALREADY_ADMIN : Result.EXISTING_USER_NOT_PROMOTED;
        }
        User admin = new User(email, encoder.encode(password), "Administrator");
        admin.makeAdmin();
        admin = users.saveAndFlush(admin);
        accounts.createFor(admin.getId()); // login returns the user's account, so an admin has one like everyone
        audit.record(Entry.ok(AuditAction.ADMIN_BOOTSTRAP, admin.getId(), "system:bootstrap", "USER", admin.getId(),
                "Initial administrator created from configuration"));
        return Result.CREATED;
    }
}
