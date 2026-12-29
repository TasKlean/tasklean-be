package com.tasklean.api.common.validation;

/**
 * The maximum lengths request DTOs bound their string fields to, plus the few that bound what an
 * upstream provider hands us. Centralized because most are a column width or a protocol limit that
 * more than one caller shares, and because an unbounded field fails in Postgres as a 500 rather
 * than in validation as a 400.
 */
public final class FieldLimits {

    /** RFC 5321's limit, and what the frontend's own email rule uses; the column holds 255. */
    public static final int EMAIL = 254;

    /** The name, middle_name and last_name columns on "user". */
    public static final int NAME = 100;

    /** The photo_url column on "user", holding a profile picture URL from Google. */
    public static final int PHOTO_URL = 500;

    /** The password policy's own maximum - {@link PasswordPolicyValidator} reads it from here. */
    public static final int PASSWORD = 64;

    /**
     * For a password that is only checked against a stored hash, never stored. Deliberately looser
     * than {@link #PASSWORD}: re-authentication must not reject a password that predates the
     * policy, and BCrypt reads no more than 72 bytes of it anyway.
     */
    public static final int PASSWORD_INPUT = 256;

    /** A 6-digit authenticator code or a 9-character recovery code, with room for typed spacing. */
    public static final int CODE = 32;

    /** Our opaque tokens are a 43-character Base64 URL encoding of 32 random bytes. */
    public static final int TOKEN = 64;

    /** A public entity identifier - a UUID string. The narrowest uid column ("user") holds 100. */
    public static final int UID = 100;

    /** The name column on "group". */
    public static final int GROUP_NAME = 255;

    /** The name column on "task". */
    public static final int TASK_NAME = 255;

    /**
     * How long a task may be estimated to take. The column is a plain INTEGER, so this bound is
     * ours: a chore is a chore, and a whole day of one is already beyond anything a household
     * schedules as a single job.
     */
    public static final int TASK_MINUTES = 1440;

    /** The name column on "category" and on "tag" — a group-scoped label. */
    public static final int LABEL_NAME = 100;

    /**
     * How many tags one task may carry. Ours, not a column's: past a handful of labels on a single
     * chore the tags have stopped helping anybody find it.
     */
    public static final int TASK_TAGS = 5;

    /** The color columns, which hold a `#RRGGBB` hex code and nothing else. */
    public static final int COLOR = 7;

    /** The icon column on "category" — a name the frontend resolves to a glyph. */
    public static final int ICON = 50;

    /**
     * An IANA zone name. The longest the database carries is "America/Argentina/ComodRivadavia" at
     * 32 characters, so this is roomy on purpose - the zone database gains names.
     */
    public static final int TIME_ZONE = 64;

    /** A free-text description. The column is TEXT, so this bound is ours, not Postgres's. */
    public static final int DESCRIPTION = 2000;

    /**
     * A search string a list endpoint narrows itself by. Nothing is stored, so the bound is only to
     * refuse a paste: longer than this is nobody's search. Mirrors the frontend's own
     * {@code QUERY_MAX_LENGTH} - the frontend trims to it before sending, so a longer value
     * arriving means a hand-edited URL, and the 400 is the point.
     */
    public static final int SEARCH_TEXT = 100;

    /** A Google ID token is a JWT of roughly 1-2KB; enough headroom without inviting a flood. */
    public static final int GOOGLE_ID_TOKEN = 4096;

    /** An image MIME type; the allowlist on the field is what actually narrows it. */
    public static final int CONTENT_TYPE = 100;

    /**
     * The largest image we sign for, in bytes. One cap for every purpose rather than one each:
     * the point is to refuse something absurd, and a @Max on the request makes it a 400 before
     * a signature exists. Phone photos are 3-8MB, so the frontend downscales first.
     */
    public static final long IMAGE_BYTES = 5L * 1024 * 1024;

    /**
     * How many images one call may ask for read URLs for. Sized by the biggest screen there is:
     * a board page of 100 chores, plus the distinct avatars on it, is one call rather than two.
     */
    public static final int SIGN_BATCH = 128;

    /** The per-login nonce secret the frontend generates and we only hash. */
    public static final int NONCE = 256;

    /**
     * An opaque page cursor - our own Base64 of a timestamp and a row id, handed out by the
     * previous page. Nothing is stored, so the bound only refuses a paste: a longer value cannot
     * be one of ours and is rejected before it is decoded.
     */
    public static final int CURSOR = 128;

    /**
     * The largest page any list endpoint will return, cursor-paged or offset-paged alike. One cap
     * for every such endpoint: a @Max on the request makes an absurd page a 400 rather than a
     * query that reads a table.
     */
    public static final int PAGE_SIZE = 100;

    /** How many tasks a board page holds when the caller names no size. */
    public static final int TASK_PAGE_SIZE = 20;

    /** How many notifications a page holds when the caller names no size - a dropdown's worth. */
    public static final int NOTIFICATION_PAGE_SIZE = 20;

    /**
     * What somebody wrote about one instance of a chore - "the hoover bag needs changing".
     * A TEXT column, so this bound is a judgement rather than the column's: a note is a remark
     * on a single occurrence, and anything longer belongs in the task's description.
     */
    public static final int COMPLETION_NOTE = 1000;

    // One settings write carries at most every event once per channel. Capped rather than left to
    // the enum's size so a caller cannot send the same entry ten thousand times.
    public static final int NOTIFICATION_SETTINGS_BATCH = 256;

    /**
     * A push service's address for one subscription. Opaque and third-party: Google's run to
     * about 190 characters and Microsoft's to about 400, and nothing in the standard caps them,
     * so the bound is generous rather than measured.
     */
    public static final int PUSH_ENDPOINT = 1000;

    // Both are base64url of a fixed length - 65 bytes and 16 - so this only refuses the absurd.
    public static final int PUSH_KEY = 255;


    private FieldLimits() {
    }
}
