package com.tasklean.api.common;

import com.tasklean.api.common.exception.InvalidRequestException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Encodes and decodes the opaque cursor a keyset-paged list pages by. The cursor carries the sort
 * key of the last row handed out - a timestamp and that row's uid - so the next page resumes from
 * there instead of counting rows, which is what keeps paging stable while the table grows at the
 * end it would otherwise count from.
 *
 * <p>The tiebreak is the uid, never a row id: a cursor is handed to a client, and Base64 is
 * encoding rather than secrecy. Bible: <b>AuditLog design</b>.
 */
@Component
public class KeysetCursor {

    private static final String SEPARATOR = "|";

    // Quoted, not concatenated into a pattern: the separator is a regex metacharacter, and this
    // way it is compiled once and reads as the literal it is.
    private static final Pattern SEPARATOR_PATTERN = Pattern.compile(Pattern.quote(SEPARATOR));

    // Retires the previous shape safely: a row id reads as a valid uid, so without the marker a
    // timestamp|rowId cursor would resume from a position no row occupies.
    private static final String FORMAT = "v2";

    private static final int PARTS = 3;

    /**
     * Encodes a row's sort key as a cursor. Which timestamp that is belongs to the caller: the
     * audit feed pages by when an entry was written, a task's history by when its instance was
     * recorded.
     *
     * @param timestamp the leading sort key of the last row on the page just produced
     * @param uid       that row's uid, the tiebreak
     * @return the cursor the caller passes to resume after it
     */
    public String encode(LocalDateTime timestamp, String uid) {
        String raw = FORMAT + SEPARATOR + timestamp + SEPARATOR + uid;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes());
    }

    /**
     * Decodes a cursor back into the position to resume after.
     *
     * @param cursor the cursor from a previous page, or {@code null}/blank for the first page
     * @return the position to read after, or {@code null} to start at the first row
     * @throws InvalidRequestException if the cursor is not one we handed out
     */
    public Position decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }

        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor));
            // Limited to three, so a uid holding the separator survives in the last part rather
            // than splitting the position in two.
            String[] parts = SEPARATOR_PATTERN.split(raw, PARTS);

            if (parts.length != PARTS || !FORMAT.equals(parts[0]) || parts[2].isBlank()) {
                throw new IllegalArgumentException("not a cursor of this shape");
            }

            return new Position(LocalDateTime.parse(parts[1]), parts[2]);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            // Anything unparseable is refused rather than silently read as the first page: a client
            // retrying a corrupted cursor would otherwise loop over page one forever.
            throw new InvalidRequestException("The page cursor is not valid", ErrorCodes.PAGE_CURSOR_INVALID);
        }
    }

    /** Where a page resumes from: the sort key of the last row the caller already has. */
    public record Position(LocalDateTime timestamp, String uid) {
    }
}
