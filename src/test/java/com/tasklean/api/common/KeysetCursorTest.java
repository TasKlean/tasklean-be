package com.tasklean.api.common;

import com.tasklean.api.common.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The opaque page cursor. Depends on nothing, so every case is provable without a mock - which is
 * the point of it being its own component rather than a pair of helpers on whichever service pages.
 */
class KeysetCursorTest {

    private static final String UID = "al-7f3c";

    private final KeysetCursor keysetCursor = new KeysetCursor();

    private static String cursorHolding(String payload) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes());
    }

    @Test
    void decode_aCursorThisComponentEncoded_returnsTheSamePosition() {
        LocalDateTime when = LocalDateTime.now(ZoneOffset.UTC);

        KeysetCursor.Position position = keysetCursor.decode(keysetCursor.encode(when, UID));

        assertThat(position.timestamp()).isEqualTo(when);
        assertThat(position.uid()).isEqualTo(UID);
    }

    @Test
    void encode_always_carriesTheUidAndNoRowId() {
        // Base64 is encoding, not secrecy - the payload reads straight out of a cursor, which is
        // why the tiebreak is the uid rather than a row id.
        String decoded = new String(Base64.getUrlDecoder()
                .decode(keysetCursor.encode(LocalDateTime.of(2026, 11, 6, 12, 0), UID)));

        assertThat(decoded).isEqualTo("v2|2026-11-06T12:00|" + UID);
    }

    @Test
    void decode_noCursor_startsAtTheFirstRow() {
        assertThat(keysetCursor.decode(null)).isNull();
        assertThat(keysetCursor.decode("  ")).isNull();
    }

    @Test
    void decode_cursorThatIsNotBase64_isRefused() {
        assertThatThrownBy(() -> keysetCursor.decode("not a cursor!!"))
                .isInstanceOf(InvalidRequestException.class)
                .extracting(e -> ((InvalidRequestException) e).getCode())
                .isEqualTo(ErrorCodes.PAGE_CURSOR_INVALID);
    }

    @Test
    void decode_cursorFromTheRowIdFormat_isRefusedRatherThanReadAsAUid() {
        // Why the payload carries a marker: "123" is a valid uid, so a cursor from the old shape
        // would otherwise resume from a position no row occupies and return the wrong page.
        assertThatThrownBy(() -> keysetCursor.decode(cursorHolding("2026-11-06T12:00|123")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void decode_cursorWithAnUnparseableTimestamp_isRefused() {
        assertThatThrownBy(() -> keysetCursor.decode(cursorHolding("v2|not-a-moment|" + UID)))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void decode_cursorMissingItsUid_isRefused() {
        // Silently starting over would loop a retrying client across page one forever.
        assertThatThrownBy(() -> keysetCursor.decode(cursorHolding("v2|2026-11-06T12:00")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> keysetCursor.decode(cursorHolding("v2|2026-11-06T12:00| ")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void decode_uidHoldingTheSeparator_survivesWhole() {
        // The split is limited, so a uid carrying the separator is not cut in half.
        KeysetCursor.Position position =
                keysetCursor.decode(cursorHolding("v2|2026-11-06T12:00|od|d"));

        assertThat(position.uid()).isEqualTo("od|d");
    }
}
