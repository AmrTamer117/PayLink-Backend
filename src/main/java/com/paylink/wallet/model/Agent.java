package com.paylink.wallet.model;

import jakarta.persistence.*;
import lombok.*;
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