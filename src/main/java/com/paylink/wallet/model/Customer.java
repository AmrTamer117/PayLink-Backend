package com.paylink.wallet.model;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

@Entity
@DiscriminatorValue("CUSTOMER")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Customer extends Account {

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_level", length = 20)
    @Builder.Default
    private VerificationLevel verificationLevel = VerificationLevel.BASIC;
}