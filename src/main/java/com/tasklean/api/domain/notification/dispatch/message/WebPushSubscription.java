package com.tasklean.api.domain.notification.dispatch.message;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One push address as the sender needs it: where to post, and the two keys the payload is encrypted
 * to. Named after the browser object it comes from, so the sender and the client recognise it.
 *
 * @param uid      the subscription row, for tracing only — it is what makes one send nameable among
 *                 the several a notification fans out into. A reported-gone report names the
 *                 endpoint instead, a 410 killing every row that holds it rather than only this one
 * @param endpoint the push service's URL for this subscription, and so its identity
 * @param p256dh   the subscription's public key
 * @param auth     the subscription's auth secret
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WebPushSubscription(String uid, String endpoint, String p256dh, String auth) {
}
