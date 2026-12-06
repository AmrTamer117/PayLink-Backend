package com.paylink.wallet.model;

import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@Entity
@DiscriminatorValue("ADMIN")
@SuperBuilder
@NoArgsConstructor
public class AdminAccount extends StaffAccount {
}