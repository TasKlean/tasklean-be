package com.tasklean.api.domain.pushsubscription.dto;

/**
 * The public half of the VAPID key pair, which a browser needs to subscribe with.
 *
 * @param publicKey the key, base64url of the uncompressed P-256 point, as the Push API wants it
 */
public record VapidKeyResponse(String publicKey) {
}
