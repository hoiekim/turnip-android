package com.hoiekim.turnip.modelupdates

/**
 * Typed failures for the OTA model update flow.
 *
 * The service never throws these to its caller — `checkForUpdates` catches everything and records it on `lastError` —
 * but they are typed (not stringly) so callers and tests can discriminate on the failure kind. The one non-trivial
 * payload ([Network]'s underlying error) is kept as its `String` description, as the iOS app boxes it.
 */
sealed class ModelUpdateError(message: String) : Exception(message) {
    /** The endpoint or download URL was not `https`. Model bytes are trust material; they never move over plaintext. */
    data object EndpointNotHTTPS : ModelUpdateError("endpointNotHTTPS")

    /**
     * The manifest didn't decode, or its `version` can't name a file in the store (anything outside `[A-Za-z0-9._-]`,
     * or a leading dot). Checked before any download; nothing staged is touched.
     */
    data object InvalidManifest : ModelUpdateError("invalidManifest")

    /** The downloaded bytes were not the manifest's `byte_size` long. Nothing is staged. */
    data object SizeMismatch : ModelUpdateError("sizeMismatch")

    /**
     * The downloaded bytes did not match the manifest's SHA-256. Nothing is staged — a corrupt model must never replace
     * a working one.
     */
    data object ChecksumMismatch : ModelUpdateError("checksumMismatch")

    /**
     * Any transport failure underneath the client, including an HTTP status other than success (an expired presigned
     * `url` answers 403). Recorded, not thrown, so a failed check is silent to the user and nothing staged changes.
     */
    data class Network(val underlying: String) : ModelUpdateError("network(underlying: $underlying)")
}
