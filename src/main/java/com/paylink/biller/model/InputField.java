package com.paylink.biller.model;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "input_field")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InputField {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "service_id", nullable = false)
    private BillerService service;

    @Column(name = "field_name", length = 64, nullable = false)
    private String fieldName;

    @Column(name = "display_name", length = 100, nullable = false)
    private String displayName;

    @Column(name = "data_type", length = 30, nullable = false)
    private String dataType;

    @Column(name = "is_required", nullable = false)
    @Builder.Default
    private boolean required = true;

    @Column(name = "validation_rule", length = 255)
    private String validationRule;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private int displayOrder = 1;
}