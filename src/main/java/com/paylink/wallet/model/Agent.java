package com.paylink.wallet.model;

import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.Transient;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;

@Entity
@DiscriminatorValue("AGENT")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Agent extends Account {

    @Column(name = "shop_name", length = 120)
    private String shopName;

    @Column(name = "terminal_id", length = 50)
    private String terminalId;

    @Transient
    @Builder.Default
    private BigDecimal commissionRate = new BigDecimal("0.4000");
}