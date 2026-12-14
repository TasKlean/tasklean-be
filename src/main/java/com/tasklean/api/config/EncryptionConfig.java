package com.tasklean.api.config;

import com.tasklean.api.common.SecretCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The ciphers for secrets that have to be recoverable, one per key. Separate keys so that the
 * blast radius of each is only what it protects.
 */
@Configuration
public class EncryptionConfig {

    /** Bean name for the cipher protecting the stored TOTP secret. */
    public static final String TWO_FACTOR_CIPHER = "twoFactorCipher";

    /** Bean name for the cipher protecting a credential on a notification message. */
    public static final String NOTIFICATION_CIPHER = "notificationCipher";

    /**
     * The cipher for the stored TOTP secret.
     *
     * @param encodedKey Base64 of 32 random bytes, from {@code TWO_FACTOR_ENC_KEY}
     * @return the cipher
     */
    @Bean(TWO_FACTOR_CIPHER)
    public SecretCipher twoFactorCipher(@Value("${twofactor.encryption-key}") String encodedKey) {
        return new SecretCipher(encodedKey, "TWO_FACTOR_ENC_KEY");
    }

    /**
     * The cipher for a credential travelling on a notification message — a verification code or a
     * password-reset token, which the broker and its dead-letter queues must only ever see as
     * ciphertext.
     *
     * <p>Its own key, not the two-factor one: the notification sender has to decrypt a reset token,
     * and giving it the key to every stored 2FA secret to do so would be a far larger blast radius
     * than it needs.
     *
     * @param encodedKey Base64 of 32 random bytes, from {@code NOTIFICATION_ENC_KEY}
     * @return the cipher
     */
    @Bean(NOTIFICATION_CIPHER)
    public SecretCipher notificationCipher(
            @Value("${notifications.encryption-key}") String encodedKey) {
        return new SecretCipher(encodedKey, "NOTIFICATION_ENC_KEY");
    }
}
