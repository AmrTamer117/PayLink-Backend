package com.paylink.wallet.model;

import com.paylink.wallet.model.Role;
import com.paylink.common.model.PreferredLanguage;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.Instant;

@Entity
@Table(name = "app_user", uniqueConstraints = {
        @UniqueConstraint(name = "uk_app_user_phone", columnNames = "phone_number"),
        @UniqueConstraint(name = "uk_app_user_email", columnNames = "email"),
        @UniqueConstraint(name = "uk_app_user_national_id", columnNames = "national_id"),
        @UniqueConstraint(name = "uk_app_user_terminal_id", columnNames = "terminal_id")
})
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@DiscriminatorColumn(name = "role", discriminatorType = DiscriminatorType.STRING, length = 20)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PROTECTED)
public abstract class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", insertable = false, updatable = false, length = 20, nullable = false)
    private Role role;

    @Column(name = "full_name", length = 100, nullable = false)
    private String fullName;

    @Column(name = "phone_number", length = 15, nullable = false)
    private String phoneNumber;

    @Column(name = "email", length = 255, nullable = false)
    private String email;

    @Column(name = "password_hash", length = 255, nullable = false)
    private String passwordHash;

    @Column(name = "national_id", length = 14)
    private String nationalId;

    @Enumerated(EnumType.STRING)
    @Column(name = "preferred_language", length = 5, nullable = false)
    @Builder.Default
    private PreferredLanguage preferredLanguage = PreferredLanguage.EN;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    @Builder.Default
    private AccountStatus status = AccountStatus.ACTIVE;

    @Column(name = "is_manually_blocked", nullable = false)
    @Builder.Default
    private boolean manuallyBlocked = false;

    @Column(name = "blocked_until")
    private Instant blockedUntil;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public boolean isEffectivelyBlocked(Instant now) {
        if (this.manuallyBlocked || this.status == AccountStatus.BLOCKED) {
            return true;
        }
        return this.blockedUntil != null && now.isBefore(this.blockedUntil);
    }
}