package app.syncbeat.audio

/**
 * Music source abstraction. A source is only usable in a room if the way it delivers audio is actually permitted.
 * Nothing here scrapes, extracts protected streams or bypasses DRM; unavailable providers are listed with the reason instead of faked.
 */
enum class SourceKind { LOCAL_FILES, ONLINE }
enum class IntegrationStatus { AVAILABLE, NOT_INTEGRATED }

/** How a source's audio may move between phones. */
enum class DeliveryModel {
    /** The host reads the user's own file and streams it to authenticated room members (implemented). */
    HOST_STREAMS_LOCAL_FILE,
    /** Every phone plays the same item through its own authorised subscription/SDK; only the timeline is synchronised (requires provider SDK + licence). */
    EACH_DEVICE_AUTHORISED_PLAYBACK,
    /** The provider forbids redistribution and offers no per-device playback SDK usable for synchronisation. */
    NOT_PERMITTED
}

data class MusicSourceInfo(val id: String, val displayName: String, val kind: SourceKind, val status: IntegrationStatus, val delivery: DeliveryModel, val note: String)

interface MusicSourceProvider { val info: MusicSourceInfo }

object MusicSources {
    val localFiles = MusicSourceInfo("local", "Files on this phone", SourceKind.LOCAL_FILES, IntegrationStatus.AVAILABLE, DeliveryModel.HOST_STREAMS_LOCAL_FILE,
        "Picked with the system file picker. The host streams the file to authenticated room members over the local network; content hash is verified on every receiver; nothing is uploaded anywhere.")
    /** Documented, not faked: these would each need a licence and an official SDK, and none of them permits the host to re-stream audio to other phones. */
    val online = listOf(
        MusicSourceInfo("spotify", "Spotify", SourceKind.ONLINE, IntegrationStatus.NOT_INTEGRATED, DeliveryModel.EACH_DEVICE_AUTHORISED_PLAYBACK,
            "Would need the Spotify SDK, a Premium account on every phone and Spotify's agreement for synchronised group playback. Audio may not be extracted or re-streamed."),
        MusicSourceInfo("youtube_music", "YouTube Music", SourceKind.ONLINE, IntegrationStatus.NOT_INTEGRATED, DeliveryModel.NOT_PERMITTED,
            "No public playback SDK for third-party apps; extracting stream URLs violates the terms of service and is not done."),
        MusicSourceInfo("apple_music", "Apple Music", SourceKind.ONLINE, IntegrationStatus.NOT_INTEGRATED, DeliveryModel.EACH_DEVICE_AUTHORISED_PLAYBACK,
            "MusicKit playback needs a subscription on each device and Apple's developer agreement; DRM-protected audio cannot be streamed by a host."),
        MusicSourceInfo("radio_direct", "Licensed direct-URL radio / podcasts", SourceKind.ONLINE, IntegrationStatus.NOT_INTEGRATED, DeliveryModel.EACH_DEVICE_AUTHORISED_PLAYBACK,
            "A candidate for a future version: each phone fetches the same publicly licensed stream itself and only the start time is synchronised. Not built yet.")
    )
    val all get() = listOf(localFiles) + online
    /** A source may only be offered to users when it is integrated AND its delivery model is permitted. */
    fun usable(s: MusicSourceInfo) = s.status == IntegrationStatus.AVAILABLE && s.delivery != DeliveryModel.NOT_PERMITTED
}
