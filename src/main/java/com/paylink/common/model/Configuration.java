package com.paylink.common.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "configuration", uniqueConstraints = {
        @UniqueConstraint(name = "uk_configuration_key", columnNames = "config_key")
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Configuration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "config_key", length = 100, nullable = false)
    private String configKey;

    @Column(name = "value", length = 255, nullable = false)
    private String value;

    @Column(name = "value_type", length = 32, nullable = false)
    private String valueType;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    protected void onSave() {
        this.updatedAt = Instant.now();
    }
}