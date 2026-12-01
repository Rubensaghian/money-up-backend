package com.moneyup.backend;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

@Entity
@Table(name = "user_profile_picture")
@Getter
@Setter
public class ProfilePicture {
    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "content_type", nullable = false, columnDefinition = "text")
    private String contentType;

    @Column(nullable = false, columnDefinition = "bytea")
    private byte[] data;
}
