package com.jianofreo.job.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** A key for the developer API. The key itself is shown once and never stored. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "api_keys", indexes = @Index(name = "api_keys_user", columnList = "userId"))
public class ApiKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(nullable = false)
    private Integer userId;

    @Column(nullable = false, length = 60)
    private String name;

    /** SHA-256. Fast is fine here: a key is 256 random bits, so it can't be guessed like a password. */
    @Column(nullable = false, unique = true, length = 64)
    private String keyHash;

    /** The first characters, so people can tell their keys apart. */
    @Column(nullable = false, length = 16)
    private String prefix;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant lastUsedAt;
}
